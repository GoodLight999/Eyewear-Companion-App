package io.github.goodlight999.eyewear.core

/**
 * 話し始めを切らないための前後の音の保持。
 *
 * - 音量ゲートが閉じているあいだの音を [preRollSamples] ぶん取っておき、ゲートが開いたら VAD に先に渡す。
 *   これがないと、ゲートを開けた一つ目の大きな音より前（子音や小さい話し始め）が VAD に届かない。
 * - VAD に渡した音を [historySamples] ぶん覚えておき、VAD が切り出した区間の前に [padSamples] ぶん足す。
 *   Silero VAD（sherpa-onnx）は、話し声と判定した最初の窓の約64ミリ秒前からしか区間を切らないため。
 *   足すのは一つ前の区間の終わりまでにとどめ、同じ音を二度書き起こさないようにする。
 */
class SpeechOnset(
    sampleRate: Int = 16000,
    preRollSec: Float = 0.6f,
    padSec: Float = 0.5f,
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

    /** VAD が切り出した区間（start は VAD に渡した音の通し番号）の前に、覚えている音を足して返す。 */
    fun padFront(start: Long, samples: FloatArray): FloatArray {
        val histStart = fed - historySize
        val from = maxOf(start - padSamples, histStart, lastEnd, 0L)
        lastEnd = maxOf(lastEnd, start + samples.size)
        val n = (start - from).toInt()
        if (n <= 0) return samples
        val out = FloatArray(n + samples.size)
        var pos = histStart
        var written = 0
        for (f in history) {
            val fEnd = pos + f.size
            if (fEnd > from && pos < start) {
                val a = (maxOf(from, pos) - pos).toInt()
                val b = (minOf(start, fEnd) - pos).toInt()
                f.copyInto(out, written, a, b)
                written += b - a
            }
            pos = fEnd
        }
        // from は覚えている範囲の中なので、written は n と同じになる
        samples.copyInto(out, written)
        return if (written == n) out else out.copyOf(written + samples.size)
    }

    fun reset() {
        preRoll.clear(); preRollSize = 0
        history.clear(); historySize = 0
        fed = 0; lastEnd = 0
    }
}
