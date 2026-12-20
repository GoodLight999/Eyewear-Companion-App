package io.github.goodlight999.eyewear.core

/**
 * 「訳す先」の言語で話された声を訳さないための判断。
 *
 * 1. 声の言語を聞き分ける（アプリ側。Whisper tiny）。
 * 2. 訳す先の言語だと出たら、その言語で書き起こし直し、文字の種類で確かめる。
 * 3. 確かめても訳す先の言語らしければ、訳さず読み上げもしない。
 */
object OwnLanguage {
    /** 書き起こしの文字のうち、その言語の文字がこの割合以上なら「その言語らしい」とみなす。 */
    const val SCRIPT_SHARE = 0.5f

    private val LATIN_LANGS = setOf("en", "fr", "de", "es", "it", "pt", "nl", "pl", "vi")

    /**
     * 文字の種類から見て、[text] が [lang]（ISO 639-1）で書かれていそうか。
     * 日本語・中国語・韓国語では、混ざった英単語は1語を1文字として数える。
     * 文字が1つもないとき、文字の種類では決められない言語のときは null。
     * ラテン文字の言語どうし（英語とフランス語など）は区別できない。
     */
    fun looksLike(text: String, lang: String): Boolean? {
        var letters = 0
        var kana = 0
        var han = 0
        var hangul = 0
        var latin = 0
        var greek = 0
        var arabic = 0
        var latinWords = 0
        var inLatin = false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val script = Character.UnicodeScript.of(cp)
            if (!Character.isLetter(cp)) { inLatin = false; continue }
            letters++
            if (script == Character.UnicodeScript.LATIN) { if (!inLatin) latinWords++; inLatin = true } else inLatin = false
            when (script) {
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> kana++
                Character.UnicodeScript.HAN -> han++
                Character.UnicodeScript.HANGUL -> hangul++
                Character.UnicodeScript.LATIN -> latin++
                Character.UnicodeScript.GREEK -> greek++
                Character.UnicodeScript.ARABIC -> arabic++
                else -> Unit
            }
        }
        if (letters == 0) return null
        fun share(n: Int) = n.toFloat() / letters >= SCRIPT_SHARE
        // 日中韓の文に混ざる英単語（iPhone など）は、1語を1文字として数える
        val cjkLetters = letters - latin + latinWords
        fun cjkShare(n: Int) = n.toFloat() / cjkLetters >= SCRIPT_SHARE
        return when (lang) {
            "ja" -> cjkShare(kana + han)
            "zh" -> cjkShare(han) && kana == 0
            "ko" -> cjkShare(hangul)
            "el" -> share(greek)
            "ar" -> share(arabic)
            in LATIN_LANGS -> share(latin)
            else -> null
        }
    }

    /**
     * 訳さずに飛ばすか。
     * [heard] は聞き分けた言語、[ownText] は訳す先の言語で書き起こし直した文（できなかったら null）、[own] は訳す先の言語。
     */
    fun shouldSkip(heard: String?, ownText: String?, own: String): Boolean {
        if (heard == null || heard != own) return false
        if (ownText == null) return true
        return looksLike(ownText, own) != false
    }
}
