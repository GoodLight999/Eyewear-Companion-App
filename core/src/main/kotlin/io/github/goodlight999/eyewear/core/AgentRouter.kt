package io.github.goodlight999.eyewear.core

enum class AgentTarget(val label: String) {
    CLAUDE("Claude"),
    CHATGPT("ChatGPT"),
    GEMINI("Gemini"),
    MUSE("Muse"),
}

data class RoutedCommand(val target: AgentTarget, val body: String, val explicit: Boolean)

/**
 * 発話の冒頭にある呼びかけで宛先を決める。
 * 例: 「クロード、明日の予定を整理して」→ CLAUDE /「明日の予定を整理して」
 * 呼びかけがなければ直前の宛先（初回は既定の宛先）に送る。
 */
class AgentRouter(var defaultTarget: AgentTarget = AgentTarget.CLAUDE) {
    var lastTarget: AgentTarget? = null
        private set

    /**
     * 使う人が画面で足した呼び名（あだ名など）。リポジトリには書かず、端末の設定にだけ持つ。
     * 照合は既定の呼び名と同じく、全角英数字を半角にして小文字で行う。
     */
    var extraNames: Map<AgentTarget, List<String>> = emptyMap()

    private val baseNames: List<Pair<AgentTarget, List<String>>> = listOf(
        AgentTarget.CLAUDE to listOf("claude", "クロード", "くろーど", "クロウド"),
        AgentTarget.CHATGPT to listOf(
            "chatgpt", "chat gpt", "チャットgpt", "チャットジーピーティー", "チャットジーピーティ",
            "ちゃっとgpt", "チャッピー", "gpt", "ジーピーティー",
        ),
        AgentTarget.GEMINI to listOf("gemini", "ジェミニ", "ジェミナイ", "じぇみに"),
        AgentTarget.MUSE to listOf("muse", "ミューズ", "みゅーず"),
    )

    private fun names(): List<Pair<AgentTarget, List<String>>> = baseNames.map { (t, base) ->
        t to (base + extraNames[t].orEmpty().map { normalize(it.trim()) }.filter { it.isNotEmpty() })
    }

    // 呼びかけの後ろに来がちな区切り
    private val separators = "、,，。.!！?？ 　:："
    private val honorifics = listOf("さん", "くん", "ちゃん", "さま", "様")

    fun route(utterance: String): RoutedCommand {
        val text = utterance.trim()
        // 全角英数字を半角に（1文字ずつなので位置がずれない）して小文字で照合する
        val norm = normalize(text)
        val head = norm.trimStart { it in separators }
        val prefixes = listOf("", "ねえ", "ねぇ", "おい", "hey ", "ok ", "オッケー", "ヘイ")
        for (p in prefixes) {
            if (!head.startsWith(p)) continue
            val rest = head.substring(p.length).trimStart { it in separators }
            for ((target, aliases) in names()) {
                // 長い別名から試す（"chat gpt" を "gpt" より先に）
                for (alias in aliases.sortedByDescending { it.length }) {
                    if (rest.startsWith(alias)) {
                        // 英単語の一部（museum など）は呼びかけではない。
                        if (alias.last() in 'a'..'z' && rest.getOrNull(alias.length)?.let { it in 'a'..'z' } == true) continue
                        val cut = text.length - rest.length + alias.length
                        var tail = text.substring(cut)
                        for (h in honorifics) if (tail.startsWith(h)) { tail = tail.substring(h.length) }
                        val body = tail.trimStart { it in separators }.trim()
                        lastTarget = target
                        return RoutedCommand(target, body, explicit = true)
                    }
                }
            }
        }
        val t = lastTarget ?: defaultTarget
        lastTarget = t
        return RoutedCommand(t, text, explicit = false)
    }

    /** 1文字ずつなので位置がずれない。 */
    private fun normalize(s: String) = buildString(s.length) {
        for (c in s) append((if (c in '\uFF01'..'\uFF5E') (c - 0xFEE0) else if (c == '\u3000') ' ' else c).lowercaseChar())
    }

    companion object {
        /** 画面の入力（読点・カンマ・改行区切り）を呼び名の一覧にする。 */
        fun parseNames(input: String): List<String> =
            input.split('、', ',', '，', '\n').map { it.trim() }.filter { it.isNotEmpty() }
    }
}
