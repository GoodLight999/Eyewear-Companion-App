package io.github.goodlight999.eyewear.asr

import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import io.github.goodlight999.eyewear.core.EnergyGate

/**
 * 音量ゲート → Silero VAD の二段で話し声だけを切り出す。
 * 静かなあいだは VAD も動かさない（ここが省電力の要）。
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
    private var gateWasOpen = false

    /** 1フレーム（512サンプル）を入れ、切り出せた話し声の区間を返す。 */
    fun accept(frame: FloatArray): List<FloatArray> {
        val open = gate.accept(frame)
        if (open) {
            vad.acceptWaveform(frame)
        } else if (gateWasOpen) {
            // 静かになった。VAD の中に残っている話し声を出し切る
            vad.flush()
        }
        gateWasOpen = open
        val out = mutableListOf<FloatArray>()
        while (!vad.empty()) {
            out += vad.front().samples
            vad.pop()
        }
        return out
    }

    /** いま話し声の途中か。 */
    val inSpeech: Boolean get() = vad.isSpeechDetected()

    fun reset() {
        vad.reset(); gate.reset(); gateWasOpen = false
    }

    fun release() = vad.release()
}
