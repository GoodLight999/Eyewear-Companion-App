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

    /**
     * 文ごとに分ける（翻訳の読み上げ用。速さを文の区切りで切り替えるため）。
     * 「。！？!?」と改行で切る。続く「！？」や閉じ括弧（」』）など）は同じ文に入れる（改行のあとは何も入れない）。
     * 「"」「'」は開きにも閉じにも使うので、そのあとが空白・終わり・句読点・閉じ括弧のときだけ閉じとして入れる。
     * 「.」は、そのあと（閉じ括弧のあと）に空白か終わりが続くときだけ切り、「3.5」や「Mr.」「Dr.」「e.g.」、
     * 文の頭の「1.」のような番号では切らない（「at 3.」のように数字で終わる文は切る）。
     * [max] 字を超える文は、後ろ半分にある直近の空白か読点で切る（なければ [max] 字で切る）。
     */
    fun sentences(text: String, max: Int = 300): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        fun emit() {
            val s = sb.toString().trim()
            if (s.isNotEmpty()) out += s
            sb.clear()
        }
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            sb.append(ch)
            i++
            if (ch == '\n') {
                emit()
                continue
            }
            if (ch in TERMINAL || ch == '.') {
                var j = i
                while (j < text.length && text[j] in TRAILING) {
                    if (text[j] in QUOTES) {
                        val k = j + 1
                        val closing = k == text.length || text[k].isWhitespace() || text[k] in TRAILING
                        if (!closing) break
                    }
                    j++
                }
                val end = ch != '.' || ((j == text.length || text[j].isWhitespace()) && !abbreviation(sb))
                if (end) {
                    sb.append(text, i, j)
                    i = j
                    emit()
                    continue
                }
            }
            if (sb.length >= max) {
                val cut = (sb.length - 1 downTo max / 2).firstOrNull { sb[it].isWhitespace() || sb[it] in SOFT_BREAK }
                if (cut == null) emit() else {
                    val rest = sb.substring(cut + 1)
                    sb.setLength(cut + 1)
                    emit()
                    sb.append(rest)
                }
            }
        }
        emit()
        return out
    }

    private const val TERMINAL = "。！？!?"
    private const val TRAILING = "。！？!?.…」』）)】］]〉》\"'”’"
    private const val SOFT_BREAK = "、，,"
    private const val QUOTES = "\"'"
    private val abbreviations = setOf("mr", "mrs", "ms", "dr", "prof", "st", "vs", "etc", "e.g", "i.e", "no", "jr", "sr")

    /** [sb] の最後の「.」が略語のものか、文の頭の番号（「1.」）のものか。 */
    private fun abbreviation(sb: CharSequence): Boolean {
        val before = sb.subSequence(0, sb.length - 1)
        val word = before.takeLastWhile { !it.isWhitespace() }
            .trimStart { it in "\"'“‘(（「『" }.toString().lowercase()
        val head = before.trim()
        return word in abbreviations || (head.isNotEmpty() && head.all { it.isDigit() })
    }
}
