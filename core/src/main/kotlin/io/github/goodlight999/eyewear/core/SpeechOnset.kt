package io.github.goodlight999.eyewear.core

/**
 * 話し始めを切らないための前後の音の保持。
 *
 * - 音量ゲートが閉じているあいだの音を [preRollSamples] ぶん取っておき、ゲートが開いたら VAD に先に渡す。
 *   これがないと、ゲートを開けた一つ目の大きな音より前（子音や小さい話し始め）が VAD に届かない。
 * - VAD に渡した音を少し覚えておき、VAD が切り出した区間の前に [padSamples] ぶん足す。
 *   Silero VAD（sherpa-onnx）は、話し声と判定した最初の窓の約64ミリ秒前からしか区間を切らないため。
 *   区間が出てくるのは話し終わってからなので、話し始めを VAD が見つけた時点（[markSpeechStart]）で
 *   その直前の音を写しておき、区間が出たらそれを使う（長い発話でも前の音が消えない）。
 *   足すのは一つ前の区間の終わりまでにとどめ、同じ音を二度書き起こさないようにする。
 * - 長さはどちらも1.5秒。Silero VAD は小さい話し始めに0.3〜0.6秒、遅いときは1秒近く遅れて気づくため
 *   （手元の比較で0.5秒では欠けが残り、1.5秒で0になった。OpenAI Realtime の prefix_padding_ms は300、
 *   faster-whisper の speech_pad_ms は400で、同じ考え方を長めにしたもの）。
 */
class SpeechOnset(
    sampleRate: Int = 16000,
    preRollSec: Float = 1.5f,
    padSec: Float = 1.5f,
) {
    private val preRollSamples = (sampleRate * preRollSec).toInt()
    val padSamples = (sampleRate * padSec).toInt()
    private val historySamples = preRollSamples + padSamples + sampleRate

    private val preRoll = ArrayDeque<FloatArray>()
    private var preRollSize = 0

    private val history = ArrayDeque<FloatArray>()
    private var historySize = 0

    /** VAD に渡した音の総数（sherpa-onnx の区間の start と同じ数え方）。 */
    var fed = 0L
        private set
    private var lastEnd = 0L

    /** ゲートが閉じているあいだの音を取っておく（古いものから捨てる）。 */
    fun holdWhileClosed(frame: FloatArray) {
        preRoll.addLast(frame)
        preRollSize += frame.size
        while (preRollSize - preRoll.first().size >= preRollSamples) {
            preRollSize -= preRoll.removeFirst().size
        }
    }

    /** ゲートが開いたときに、取っておいた音を古い順に返して空にする。 */
    fun takeHeld(): List<FloatArray> {
        val out = preRoll.toList()
        preRoll.clear(); preRollSize = 0
        return out
    }

    /** VAD に渡した音を覚える。 */
    fun recordFed(frame: FloatArray) {
        history.addLast(frame)
        historySize += frame.size
        fed += frame.size
        while (historySize - history.first().size >= historySamples) {
            historySize -= history.removeFirst().size
        }
    }

    /** 話し始めを VAD が見つけた時点で写しておいた、その直前の音（first は通し番号）。区間の順に並ぶ。 */
    private val onsets = ArrayDeque<Pair<Long, FloatArray>>()

    /** VAD が話し始めを見つけた（話し声の判定が切から入になった）ときに呼ぶ。直前の音を写しておく。 */
    fun markSpeechStart() {
        val buf = FloatArray(historySize)
        var w = 0
        for (f in history) { f.copyInto(buf, w); w += f.size }
        onsets.addLast((fed - historySize) to buf)
    }

    /**
     * VAD が切り出した区間（start は VAD に渡した音の通し番号）の前に、覚えている音を足して返す。
     * 区間一つにつき一度、出てきた順に呼ぶ（[markSpeechStart] で写した音を古い順に使う）。
     */
    fun padFront(start: Long, samples: FloatArray): FloatArray {
        // 写しがなければ、いま覚えている音を使う
        val (srcStart, src) = onsets.removeFirstOrNull() ?: run {
            val buf = FloatArray(historySize)
            var w = 0
            for (f in history) { f.copyInto(buf, w); w += f.size }
            (fed - historySize) to buf
        }
        val from = maxOf(start - padSamples, srcStart, lastEnd, 0L)
        lastEnd = maxOf(lastEnd, start + samples.size)
        val to = minOf(start, srcStart + src.size)
        val n = (to - from).toInt()
        if (n <= 0 || to < start) return samples
        val out = FloatArray(n + samples.size)
        src.copyInto(out, 0, (from - srcStart).toInt(), (to - srcStart).toInt())
        samples.copyInto(out, n)
        return out
    }

    /** 区間を出さずに捨てたとき（長さ0など）に、その区間の写しも捨てる。 */
    fun dropOnset() { onsets.removeFirstOrNull() }

    fun reset() {
        preRoll.clear(); preRollSize = 0
        history.clear(); historySize = 0
        onsets.clear()
        fed = 0; lastEnd = 0
    }
}
