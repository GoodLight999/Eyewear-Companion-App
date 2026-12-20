package io.github.goodlight999.eyewear.asr

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineCohereTranscribeModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import java.io.File

/** Cohere Transcribe 2（sherpa-onnx 形式）で端末内書き起こし。 */
class CohereAsr(modelDir: File, private val language: String, threads: Int) {
    private val recognizer: OfflineRecognizer

    init {
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80, dither = 0f),
            modelConfig = OfflineModelConfig(
                cohereTranscribe = OfflineCohereTranscribeModelConfig(
                    encoder = File(modelDir, "encoder.onnx").absolutePath,
                    decoder = File(modelDir, "decoder.onnx").absolutePath,
                    language = language,
                    usePunct = true,
                    useItn = true,
                ),
                tokens = File(modelDir, "tokens.txt").absolutePath,
                numThreads = threads,
                provider = "cpu",
            ),
        )
        recognizer = OfflineRecognizer(null, config)
    }

    val lang: String get() = language

    /**
     * 1回の呼び出しは最長35秒ほど。VAD で区切ったものを渡す。
     * [language] を渡すと、その1回だけ別の言語として書き起こす（モデルを読み直さない）。
     */
    fun transcribe(samples: FloatArray, language: String? = null): String {
        if (samples.isEmpty()) return ""
        val stream = recognizer.createStream()
        try {
            if (language != null && language != this.language) stream.setOption("language", language)
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    fun release() = recognizer.release()

    companion object {
        const val SAMPLE_RATE = 16000
        const val MAX_SECONDS = 30f
    }
}
