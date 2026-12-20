package io.github.goodlight999.eyewear.asr

import com.k2fsa.sherpa.onnx.SpokenLanguageIdentification
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationConfig
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationWhisperConfig
import java.io.File

/**
 * Whisper tiny で、話し声の言語を聞き分ける（書き起こしはしない）。
 * いまの sherpa-onnx（2.0.4）では Cohere Transcribe に言語の自動判定を頼めないので、別に持つ。
 * 返すのは ISO 639-1 の言語コード（"ja"、"en" など）。確からしさの値は返らない。
 */
class LanguageId(modelDir: File, threads: Int) {
    private val lid = SpokenLanguageIdentification(
        config = SpokenLanguageIdentificationConfig(
            whisper = SpokenLanguageIdentificationWhisperConfig(
                encoder = File(modelDir, ENCODER).absolutePath,
                decoder = File(modelDir, DECODER).absolutePath,
            ),
            numThreads = threads,
            debug = false,
            provider = "cpu",
        ),
    )

    /** 聞き分けた言語。分からなければ null。 */
    fun detect(samples: FloatArray): String? {
        if (samples.isEmpty()) return null
        val stream = lid.createStream()
        try {
            stream.acceptWaveform(samples, CohereAsr.SAMPLE_RATE)
            return lid.compute(stream).trim().lowercase().ifBlank { null }
        } finally {
            stream.release()
        }
    }

    fun release() = lid.release()

    companion object {
        const val ENCODER = "tiny-encoder.int8.onnx"
        const val DECODER = "tiny-decoder.int8.onnx"
    }
}
