package io.github.goodlight999.eyewear.agent

import io.github.goodlight999.eyewear.core.AgentTarget

/** 各エージェントの公式アプリと、画面から部品を見つけるための手がかり。 */
data class AgentApp(
    val target: AgentTarget,
    val packageName: String,
    /** Termux の eyewear-ask に渡す名前。CLI がなければ null。 */
    val cliName: String?,
)

object AgentApps {
    val ALL = listOf(
        AgentApp(AgentTarget.CLAUDE, "com.anthropic.claude", "claude"),
        AgentApp(AgentTarget.CHATGPT, "com.openai.chatgpt", "chatgpt"),
        AgentApp(AgentTarget.GEMINI, "com.google.android.apps.bard", "gemini"),
        AgentApp(AgentTarget.MUSE, "com.facebook.aura", null),
    )

    fun of(t: AgentTarget): AgentApp = ALL.first { it.target == t }

    /** 送信ボタンらしい説明・文字・ID */
    val SEND = Regex("(?i)(^send|send message|send prompt|submit|送信|^送る|メッセージを送信)")

    /** 生成中に出る停止ボタン */
    val STOP = Regex("(?i)(^stop|stop generating|stop response|stop streaming|生成を停止|応答を停止|^停止|^中止)")

    /** 返事の取り出しで無視する画面の飾り */
    val CHROME = Regex(
        "(?i)^(copy|コピー|share|共有|retry|再生成|regenerate|edit|編集|good response|bad response|" +
            "read aloud|読み上げ|more|その他|new chat|新しいチャット|menu|メニュー|" +
            "chatgpt|claude|gemini|muse|message|メッセージ|ask anything|何でも聞いて.*|.*に質問.*|reply to.*|" +
            "\\d{1,2}:\\d{2}|thinking.*|考え中.*|思考中.*)$"
    )
}
