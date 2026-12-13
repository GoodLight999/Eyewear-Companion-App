package io.github.goodlight999.eyewear.core

/** 書き起こし（Cohere Transcribe 2）と翻訳（PLaMo 3）の言語の対応。 */
data class Language(val label: String, val cohere: String?, val plamo: String)

object Languages {
    /** Cohere Transcribe 2 が書き起こせる14言語。PLaMo 側のコードを添える。 */
    val ALL = listOf(
        Language("日本語", "ja", "ja"),
        Language("英語", "en", "en"),
        Language("中国語（簡体）", "zh", "zh-hans"),
        Language("中国語（繁体）", "zh", "zh-hant"),
        Language("韓国語", "ko", "ko"),
        Language("フランス語", "fr", "fr"),
        Language("ドイツ語", "de", "de"),
        Language("スペイン語", "es", "es"),
        Language("イタリア語", "it", "it"),
        Language("ポルトガル語", "pt", "pt"),
        Language("オランダ語", "nl", "nl"),
        Language("ポーランド語", "pl", "pl"),
        Language("ギリシャ語", "el", "el"),
        Language("ベトナム語", "vi", "vi"),
        Language("アラビア語", "ar", "ar"),
    )

    fun byPlamo(code: String): Language = ALL.firstOrNull { it.plamo == code } ?: ALL[1]
}
