package io.github.goodlight999.eyewear

import android.content.Context
import android.content.SharedPreferences
import io.github.goodlight999.eyewear.core.AgentTarget
import io.github.goodlight999.eyewear.core.PlamoPrompt

/** 声を拾うマイク。GLASSES はメガネのマイク（Bluetooth の通話用経路を一時的に開く）。 */
enum class MicSource(val label: String) { PHONE("スマホのマイク"), GLASSES("メガネのマイク") }

/**
 * エージェントへの届け方。
 * AUTO: 画面ロックが解除されていて自動操作が有効なら自動操作、そうでなければ CLI（Muse は受け渡し）
 */
enum class AgentRoute(val label: String) {
    AUTO("おまかせ"),
    AUTOMATE("公式アプリを自動操作"),
    CLI("Termux の公式CLI"),
    HANDOFF("公式アプリに渡すだけ"),
}

class Settings(context: Context) {
    private val p: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var sourceLang: String
        get() = p.getString("sourceLang", "en")!!
        set(v) = p.edit().putString("sourceLang", v).apply()

    var targetLang: String
        get() = p.getString("targetLang", "ja")!!
        set(v) = p.edit().putString("targetLang", v).apply()

    /** 日本語訳の文体。null は指定なし（モデル任せ）。 */
    var form: PlamoPrompt.Form?
        get() = p.getString("form", null)?.let { runCatching { PlamoPrompt.Form.valueOf(it) }.getOrNull() }
        set(v) = p.edit().putString("form", v?.name).apply()

    var translateAsrModel: String
        get() = p.getString("translateAsrModel", "cohere-nano")!!
        set(v) = p.edit().putString("translateAsrModel", v).apply()

    var agentAsrModel: String
        get() = p.getString("agentAsrModel", "cohere-2b")!!
        set(v) = p.edit().putString("agentAsrModel", v).apply()

    var translatorModel: String
        get() = p.getString("translatorModel", "plamo3-0.8b-q4_0")!!
        set(v) = p.edit().putString("translatorModel", v).apply()

    var translateMic: MicSource
        get() = MicSource.valueOf(p.getString("translateMic", MicSource.PHONE.name)!!)
        set(v) = p.edit().putString("translateMic", v.name).apply()

    var agentMic: MicSource
        get() = MicSource.valueOf(p.getString("agentMic", MicSource.GLASSES.name)!!)
        set(v) = p.edit().putString("agentMic", v.name).apply()

    /** 訳をメガネで読み上げるか（切ると画面表示だけ） */
    var speakTranslation: Boolean
        get() = p.getBoolean("speakTranslation", true)
        set(v) = p.edit().putBoolean("speakTranslation", v).apply()

    /** 読み上げ中は翻訳用の録音を止めるか（自分の読み上げ音を拾う場合に） */
    var muteWhileSpeaking: Boolean
        get() = p.getBoolean("muteWhileSpeaking", false)
        set(v) = p.edit().putBoolean("muteWhileSpeaking", v).apply()

    /** 訳の一貫性のためにプロンプトへ含める直前の訳の数 */
    var historyTurns: Int
        get() = p.getInt("historyTurns", 2)
        set(v) = p.edit().putInt("historyTurns", v).apply()

    var asrThreads: Int
        get() = p.getInt("asrThreads", 2)
        set(v) = p.edit().putInt("asrThreads", v).apply()

    var llmThreads: Int
        get() = p.getInt("llmThreads", 4)
        set(v) = p.edit().putInt("llmThreads", v).apply()

    /** 翻訳の参考情報（場面の説明など） */
    var context: String
        get() = p.getString("context", "")!!
        set(v) = p.edit().putString("context", v).apply()

    /** 用語集。1行に「原語 => 訳語」 */
    var glossary: String
        get() = p.getString("glossary", "")!!
        set(v) = p.edit().putString("glossary", v).apply()

    var defaultTarget: AgentTarget
        get() = AgentTarget.valueOf(p.getString("defaultTarget", AgentTarget.CLAUDE.name)!!)
        set(v) = p.edit().putString("defaultTarget", v.name).apply()

    fun route(t: AgentTarget): AgentRoute =
        AgentRoute.valueOf(p.getString("route_${t.name}", AgentRoute.AUTO.name)!!)

    fun setRoute(t: AgentTarget, r: AgentRoute) = p.edit().putString("route_${t.name}", r.name).apply()

    var speakAgentReply: Boolean
        get() = p.getBoolean("speakAgentReply", true)
        set(v) = p.edit().putBoolean("speakAgentReply", v).apply()

    /** Termux 側の受け口スクリプト（README の手順で置く） */
    var termuxScript: String
        get() = p.getString("termuxScript", "/data/data/com.termux/files/home/bin/eyewear-ask")!!
        set(v) = p.edit().putString("termuxScript", v).apply()

    /** 自動操作で返事を待つ最長秒数 */
    var automationTimeoutSec: Int
        get() = p.getInt("automationTimeoutSec", 120)
        set(v) = p.edit().putInt("automationTimeoutSec", v).apply()

    /** 自動操作のあと元の画面（ホーム）に戻すか */
    var automationGoHome: Boolean
        get() = p.getBoolean("automationGoHome", true)
        set(v) = p.edit().putBoolean("automationGoHome", v).apply()

    /** エージェント用の大きい書き起こしモデルを使わなくなってから外すまでの分数。0 で外さない。 */
    var unloadAgentAsrAfterMin: Int
        get() = p.getInt("unloadAgentAsrAfterMin", 10)
        set(v) = p.edit().putInt("unloadAgentAsrAfterMin", v).apply()

    /**
     * メディアボタン（再生/一時停止）でエージェントを呼ぶか。
     * 入れると音楽アプリより先にこのアプリがボタンを受け取るので、既定は切ってある。
     */
    var mediaButtonForAgent: Boolean
        get() = p.getBoolean("mediaButtonForAgent", false)
        set(v) = p.edit().putBoolean("mediaButtonForAgent", v).apply()

    fun glossaryEntries(): List<PlamoPrompt.GlossaryEntry> =
        glossary.lines().mapNotNull { line ->
            val parts = line.split("=>")
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank())
                PlamoPrompt.GlossaryEntry(parts[0].trim(), parts[1].trim()) else null
        }
}
