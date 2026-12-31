package io.github.goodlight999.eyewear.asr

import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import io.github.goodlight999.eyewear.core.EnergyGate
import io.github.goodlight999.eyewear.core.SpeechOnset

/**
 * 音量ゲート → Silero VAD の二段で話し声だけを切り出す。
 * 静かなあいだは VAD も動かさない（ここが省電力の要）。
 * 話し始めを切らないよう、ゲートが開く前の音を VAD に先に渡し、区間の前にも少し音を足す（[SpeechOnset]）。
 */
class SpeechSegmenter(
    vadModelPath: String,
    minSilenceSec: Float,
    maxSpeechSec: Float,
) {
    private val vad = Vad(
        null,
        VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = vadModelPath,
                threshold = 0.5f,
                minSilenceDuration = minSilenceSec,
                minSpeechDuration = 0.25f,
                windowSize = 512,
                maxSpeechDuration = maxSpeechSec,
            ),
            sampleRate = 16000,
            numThreads = 1,
        ),
    )
    private val gate = EnergyGate()
    private val onset = SpeechOnset()
    private var gateWasOpen = false

    private var wasSpeech = false

    private fun feed(frame: FloatArray) {
        vad.acceptWaveform(frame)
        onset.recordFed(frame)
        // 話し始めを見つけた瞬間に、その直前の音を写しておく（区間が出るのは話し終わってから）
        val speech = vad.isSpeechDetected()
        if (speech && !wasSpeech) onset.markSpeechStart()
        wasSpeech = speech
    }

    /** 1フレーム（512サンプル）を入れ、切り出せた話し声の区間を返す。 */
    fun accept(frame: FloatArray): List<FloatArray> {
        val open = gate.accept(frame)
        if (open) {
            // 開いた瞬間は、閉じていたあいだに取っておいた直前の音から渡す（話し始めの小さい音を落とさない）
            if (!gateWasOpen) for (f in onset.takeHeld()) feed(f)
            feed(frame)
        } else {
            if (gateWasOpen) {
                // 静かになった。VAD の中に残っている話し声を出し切る
                vad.flush()
                wasSpeech = vad.isSpeechDetected()
            }
            onset.holdWhileClosed(frame)
            // 閉じた直後は flush の結果を回収する。閉じたままなら VAD に新しい入力はない。
            if (!gateWasOpen) return emptyList()
        }
        gateWasOpen = open
        if (vad.empty()) return emptyList()
        val out = mutableListOf<FloatArray>()
        do {
            val seg = vad.front()
            // VAD は、話し途中で止めたあと静かな音から再開すると、長さ0の区間を出すことがある
            if (seg.samples.isNotEmpty()) out += onset.padFront(seg.start, seg.samples) else onset.dropOnset()
            vad.pop()
        } while (!vad.empty())
        return out
    }

    /** いま話し声の途中か。 */
    val inSpeech: Boolean get() = vad.isSpeechDetected()

    fun reset() {
        vad.reset(); gate.reset(); onset.reset(); gateWasOpen = false; wasSpeech = false
    }

    fun release() = vad.release()
}
