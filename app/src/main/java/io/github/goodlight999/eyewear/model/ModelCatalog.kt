package io.github.goodlight999.eyewear.model

/** 端末に落とすモデル。どれも Hugging Face か GitHub Releases から直接取る。 */
data class ModelFile(val url: String, val name: String, val approxBytes: Long)

data class ModelSpec(
    val id: String,
    val label: String,
    val note: String,
    val files: List<ModelFile>,
) {
    val approxBytes: Long get() = files.sumOf { it.approxBytes }
}

object ModelCatalog {
    private fun hf(repo: String, file: String, bytes: Long) =
        ModelFile("https://huggingface.co/$repo/resolve/main/$file?download=true", file, bytes)

    private const val MB = 1_000_000L

    val VAD = ModelSpec(
        id = "silero-vad",
        label = "Silero VAD（話し声の検出）",
        note = "約2MB。必須。",
        files = listOf(
            ModelFile(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
                "silero_vad.onnx", 2 * MB,
            )
        ),
    )

    val COHERE_NANO = ModelSpec(
        id = "cohere-nano",
        label = "Cohere Transcribe 2 Nano（int8）",
        note = "約520MB。常時翻訳の書き起こし向け。軽くて電池にやさしい。",
        files = listOf(
            hf("Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8", "encoder.onnx", 3 * MB),
            hf("Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8", "encoder.onnx.data", 372 * MB),
            hf("Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8", "decoder.onnx", 1 * MB),
            hf("Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8", "decoder.onnx.data", 143 * MB),
            hf("Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8", "tokens.txt", 1 * MB),
        ),
    )

    val COHERE_2B = ModelSpec(
        id = "cohere-2b",
        label = "Cohere Transcribe 2（2B, int8）",
        note = "約2.2GB。エージェントへの指示の書き起こし向け。精度重視。",
        files = listOf(
            hf("sakurasui/cohere-transcribe-2.0-sherpa-onnx-int8", "encoder.onnx", 10 * MB),
            hf("sakurasui/cohere-transcribe-2.0-sherpa-onnx-int8", "encoder.onnx.data", 2_000 * MB),
            hf("sakurasui/cohere-transcribe-2.0-sherpa-onnx-int8", "decoder.onnx", 2 * MB),
            hf("sakurasui/cohere-transcribe-2.0-sherpa-onnx-int8", "decoder.onnx.data", 151 * MB),
            hf("sakurasui/cohere-transcribe-2.0-sherpa-onnx-int8", "tokens.txt", 1 * MB),
        ),
    )

    val PLAMO_08B = ModelSpec(
        id = "plamo3-0.8b-q4_0",
        label = "PLaMo 3 Translate 0.8B（Q4_0）",
        note = "約0.55GB。Snapdragon 向けに最適化された形式。",
        files = listOf(hf("pfnet/plamo-3-translate-0.8b-GGUF", "plamo-3-translate-0.8b-Q4_0.gguf", 550 * MB)),
    )

    val PLAMO_2B = ModelSpec(
        id = "plamo3-2b-q4_0",
        label = "PLaMo 3 Translate 2B（Q4_0）",
        note = "約1.7GB。精度は上がるが重く、電池を食う。",
        files = listOf(hf("pfnet/plamo-3-translate-2b-GGUF", "plamo-3-translate-2b-Q4_0.gguf", 1_700 * MB)),
    )

    /** 読み上げの声を話している人に合わせるとき、男女を見分けるのに使う（話者の声の特徴を出すモデル）。 */
    val SPEAKER_VOICE = ModelSpec(
        id = "campplus-speaker",
        label = "3D-Speaker CAM++（声の男女の見分け）",
        note = "約28MB。読み上げる声を「話している人の声に合わせる」ときに使う。ないときは声の高さだけで決める。",
        files = listOf(
            ModelFile(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
                "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx", 28 * MB,
            )
        ),
    )

    val ALL = listOf(VAD, COHERE_NANO, COHERE_2B, PLAMO_08B, PLAMO_2B, SPEAKER_VOICE)
    val ASR = listOf(COHERE_NANO, COHERE_2B)
    val TRANSLATORS = listOf(PLAMO_08B, PLAMO_2B)

    fun byId(id: String): ModelSpec? = ALL.firstOrNull { it.id == id }
}
