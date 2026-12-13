package io.github.goodlight999.eyewear.core

/**
 * PLaMo 3 Translate の PFML3 プロンプトを組み立てる。
 *
 * 順序はモデルカードの指定どおり:
 * dataset → context → 過去の input/output 対 → glossary → 今回の input → 空の output
 */
object PlamoPrompt {
    const val TAG = "<|plamo:tag|>"
    const val MSG = "<|plamo:msg|>"
    const val KEY = "<|plamo:key|>"
    const val VAL = "<|plamo:val|>"
    const val INDEX = "<|plamo:index|>"
    const val ITEM = "<|plamo:item|>"
    const val BOS = "<|plamo:bos|>"

    /** 生成を止める文字列。モデルカード記載の2つ。 */
    val STOP = listOf(TAG, BOS)

    enum class Form(val value: String) { PLAIN("plain"), POLITE("polite") }

    data class Turn(val source: String, val target: String)

    data class GlossaryEntry(val source: String, val target: String)

    fun build(
        text: String,
        targetLang: String,
        sourceLang: String? = null,
        form: Form? = null,
        history: List<Turn> = emptyList(),
        glossary: List<GlossaryEntry> = emptyList(),
        context: String? = null,
    ): String {
        val sb = StringBuilder()
        sb.append(TAG).append("dataset").append(MSG).append("translation")
        if (!context.isNullOrBlank()) {
            sb.append(TAG).append("context").append(MSG).append(clean(context))
        }
        for (turn in history) {
            appendInput(sb, turn.source, sourceLang)
            sb.append(TAG).append("output").append(KEY).append("lang").append(VAL).append(targetLang)
            sb.append(MSG).append(clean(turn.target))
        }
        if (glossary.isNotEmpty()) {
            sb.append(TAG).append("glossary")
            for (g in glossary) {
                sb.append(INDEX).append(clean(g.source)).append(ITEM).append(clean(g.target))
            }
        }
        appendInput(sb, text, sourceLang)
        sb.append(TAG).append("output").append(KEY).append("lang").append(VAL).append(targetLang)
        // form は日本語出力のときだけ有効
        if (form != null && targetLang == "ja") {
            sb.append(KEY).append("form").append(VAL).append(form.value)
        }
        sb.append(MSG)
        return sb.toString()
    }

    private fun appendInput(sb: StringBuilder, text: String, sourceLang: String?) {
        sb.append(TAG).append("input")
        if (!sourceLang.isNullOrBlank()) {
            sb.append(KEY).append("lang").append(VAL).append(sourceLang)
        }
        sb.append(MSG).append(clean(text))
    }

    /** 本文にタグ文字列が紛れ込むとプロンプトが壊れるので取り除く。 */
    fun clean(s: String): String {
        var out = s
        for (t in listOf(TAG, MSG, KEY, VAL, INDEX, ITEM, BOS)) out = out.replace(t, "")
        return out.trim()
    }

    /** 生成結果から停止タグ以降を落とす。 */
    fun trimOutput(raw: String): String {
        var end = raw.length
        for (s in STOP) {
            val i = raw.indexOf(s)
            if (i in 0 until end) end = i
        }
        // 途中で切れたタグの断片 "<|plamo" も落とす
        val partial = raw.lastIndexOf("<|", end - 1).takeIf { it >= 0 && !raw.substring(it, end).contains("|>") }
        if (partial != null && partial < end) end = partial
        return raw.substring(0, end).trim()
    }
}
