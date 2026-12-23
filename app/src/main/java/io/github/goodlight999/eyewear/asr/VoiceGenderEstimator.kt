package io.github.goodlight999.eyewear.asr

import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import io.github.goodlight999.eyewear.core.GenderModel
import io.github.goodlight999.eyewear.core.VoicePitch

/**
 * 話し声から、女性の声らしい確からしさ（0〜1）を出す。
 * 話者の声の特徴（3D-Speaker の CAM++、約28MB）と声の高さを [GenderModel] に通す。
 * 1区間の先頭 [MAX_SECONDS] 秒だけを見る（区間が長くても時間と電池を食わないように）。
 */
class VoiceGenderEstimator(modelPath: String) {
    private val extractor = SpeakerEmbeddingExtractor(
        null,
        SpeakerEmbeddingExtractorConfig(model = modelPath, numThreads = 1),
    )

    /** 確からしさ。声が短すぎて決められなければ null。 */
    fun femaleProbability(samples: FloatArray): Float? {
        val n = minOf(samples.size, SAMPLE_RATE * MAX_SECONDS)
        val head = if (n == samples.size) samples else samples.copyOf(n)
        val stream = extractor.createStream()
        try {
            stream.acceptWaveform(head, SAMPLE_RATE)
            stream.inputFinished()
            if (!extractor.isReady(stream)) return null
            val emb = extractor.compute(stream)
            if (emb.size != GenderModel.EMBEDDING_DIM) return null
            return GenderModel.femaleProbability(emb, VoicePitch.genderHz(head))
        } finally {
            stream.release()
        }
    }

    fun release() = extractor.release()

    companion object {
        private const val SAMPLE_RATE = 16_000
        const val MAX_SECONDS = 6
    }
}
