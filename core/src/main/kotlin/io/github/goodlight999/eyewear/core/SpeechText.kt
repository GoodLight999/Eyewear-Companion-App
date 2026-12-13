package io.github.goodlight999.eyewear.core

/** エージェントの返事を読み上げ向けに整える。 */
object SpeechText {
    private val codeFence = Regex("```[\\s\\S]*?```")
    private val inlineCode = Regex("`([^`]*)`")
    private val link = Regex("\\[([^\\]]+)]\\((?:[^)]+)\\)")
    private val url = Regex("https?://\\S+")
    private val heading = Regex("(?m)^#{1,6}\\s*")
    private val bullet = Regex("(?m)^\\s*(?:[-*+]|\\d+[.)])\\s+")
    private val emphasis = Regex("(\\*\\*|__|\\*|_)(.+?)\\1")
    private val table = Regex("(?m)^\\|.*\\|\\s*$")

    fun forSpeech(markdown: String): String {
        var s = markdown
        s = codeFence.replace(s, "（コードは画面に表示します）")
        s = table.replace(s, "")
        s = link.replace(s) { it.groupValues[1] }
        s = url.replace(s, "リンク")
        s = inlineCode.replace(s) { it.groupValues[1] }
        s = heading.replace(s, "")
        s = bullet.replace(s, "")
        s = emphasis.replace(s) { it.groupValues[2] }
        return s.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** TTS は1回の文字数に上限があるので文の切れ目で分ける。 */
    fun chunks(text: String, max: Int = 300): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        val sentenceEnd = "。！？!?\n."
        for (ch in text) {
            sb.append(ch)
            if ((ch in sentenceEnd && sb.length >= max / 3) || sb.length >= max) {
                out += sb.toString().trim(); sb.clear()
            }
        }
        if (sb.isNotBlank()) out += sb.toString().trim()
        return out.filter { it.isNotEmpty() }
    }
}
