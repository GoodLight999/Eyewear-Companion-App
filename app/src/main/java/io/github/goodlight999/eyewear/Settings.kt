package io.github.goodlight999.eyewear

import android.content.Context
import android.content.SharedPreferences
import io.github.goodlight999.eyewear.core.AgentRouter
import io.github.goodlight999.eyewear.core.AgentTarget
import io.github.goodlight999.eyewear.core.EyewearProfile
import io.github.goodlight999.eyewear.core.PlamoPrompt
import io.github.goodlight999.eyewear.core.SettingsBackup
import io.github.goodlight999.eyewear.core.online.OnlineProvider
import io.github.goodlight999.eyewear.online.KeyVault
import io.github.goodlight999.eyewear.online.SecretStore
import io.github.goodlight999.eyewear.util.Speaker
import java.time.LocalDate
import java.time.LocalDateTime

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

/**
 * メガネのマイクの開き方。
 * VOICE_RECOGNITION: Bluetooth の「音声認識モード」（BluetoothHeadset.startVoiceRecognition）。メガネのダブルタップに応える正式な返事でもある
 * COMMUNICATION: 通話用経路を直接選ぶ（AudioManager.setCommunicationDevice）
 * AUTO: 音声認識モードを試し、だめなら通話用経路
 */
enum class GlassesMicMethod(val label: String) {
    AUTO("自動（音声認識モード → 通話経路）"),
    VOICE_RECOGNITION("音声認識モードだけ"),
    COMMUNICATION("通話経路だけ"),
}

/** メガネの制御（SPP）でつなぐ先。AUTO は SDP で探し、だめなら 1番、16番の順に試す。 */
enum class SppChannel(val label: String) {
    AUTO("自動（SDP → 1 → 16）"),
    SDP("SDP で探す"),
    CH1("1番に直接"),
    CH16("16番に直接"),
}

/** 訳を読み上げる声の選び方。 */
enum class VoiceMode(val label: String) {
    MATCH_SPEAKER("話している人の声に合わせる"),
    FEMALE("いつも女性の声"),
    MALE("いつも男性の声"),
    ENGINE_DEFAULT("端末の標準の声"),
}

/** 翻訳をどこでするか。 */
enum class TranslateEngine(val label: String) {
    DEVICE("端末で（オフライン）"),
    ONLINE_FREE("オンライン・無料枠（Gemini）"),
    ONLINE_PAID("オンライン・有料枠"),
}

class Settings(context: Context, private val secrets: KeyVault = SecretStore(context)) {
    private val p: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // 読み込んだファイルなどで型や名前が違う値が入っていても落ちないように、既定値に戻して読む
    private fun int(name: String, def: Int): Int = runCatching { p.getInt(name, def) }.getOrDefault(def)
    private fun bool(name: String, def: Boolean): Boolean = runCatching { p.getBoolean(name, def) }.getOrDefault(def)
    private fun str(name: String, def: String): String = runCatching { p.getString(name, def) }.getOrNull() ?: def
    private inline fun <reified E : Enum<E>> enum(name: String, def: E): E =
        runCatching { enumValueOf<E>(p.getString(name, def.name) ?: def.name) }.getOrDefault(def)

    var agentEnabled: Boolean
        get() = bool("agentEnabled", true)
        set(v) = p.edit().putBoolean("agentEnabled", v).apply()

    var sourceLang: String
        get() = str("sourceLang", "en")
        set(v) = p.edit().putString("sourceLang", v).apply()

    var targetLang: String
        get() = str("targetLang", "ja")
        set(v) = p.edit().putString("targetLang", v).apply()

    /** 日本語訳の文体。null は指定なし（モデル任せ）。 */
    var form: PlamoPrompt.Form?
        get() = runCatching { p.getString("form", null)?.let { PlamoPrompt.Form.valueOf(it) } }.getOrNull()
        set(v) = p.edit().putString("form", v?.name).apply()

    var translateAsrModel: String
        get() = str("translateAsrModel", "cohere-nano")
        set(v) = p.edit().putString("translateAsrModel", v).apply()

    var agentAsrModel: String
        get() = str("agentAsrModel", "cohere-2b")
        set(v) = p.edit().putString("agentAsrModel", v).apply()

    var translatorModel: String
        get() = str("translatorModel", "plamo3-0.8b-q4_0")
        set(v) = p.edit().putString("translatorModel", v).apply()


    var agentMic: MicSource
        get() = enum("agentMic", MicSource.GLASSES)
        set(v) = p.edit().putString("agentMic", v.name).apply()

    /** 訳をメガネで読み上げるか（切ると画面表示だけ） */
    var speakTranslation: Boolean
        get() = bool("speakTranslation", true)
        set(v) = p.edit().putBoolean("speakTranslation", v).apply()

    /** 読み上げの音量（％）。100 で端末のメディア音量のまま、200 まで持ち上げられる。 */
    var speechVolume: Int
        get() = int("speechVolume", 100).coerceIn(0, Speaker.MAX_VOLUME)
        set(v) = p.edit().putInt("speechVolume", v).apply()

    /** 訳を読み上げる速さ（％）。100 が端末の標準。 */
    var speechRate: Int
        get() = int("speechRate", 120).coerceIn(Speaker.MIN_RATE, Speaker.MAX_RATE)
        set(v) = p.edit().putInt("speechRate", v).apply()

    /**
     * 翻訳（オンラインでも端末の読み上げでも）で訳の声が溜まったときに追いつく最大の速さ（％）。訳の声は捨てずに、溜まったらこの速さへ一気に切り替え、
     * 追いついたらふだんの速さ（[speechRate]）に戻す。ふだんの速さ以下にすると追いつかない。
     */
    var catchUpRate: Int
        get() = int("catchUpRate", 200).coerceIn(MIN_CATCH_UP_RATE, MAX_CATCH_UP_RATE)
        set(v) = p.edit().putInt("catchUpRate", v).apply()

    /** 周りの騒音に合わせて読み上げを大きくするか */
    var autoVolume: Boolean
        get() = bool("autoVolume", true)
        set(v) = p.edit().putBoolean("autoVolume", v).apply()

    /** 騒音に合わせる強さ（％）。100 でうるさい場所なら最大 +12dB */
    var autoVolumeStrength: Int
        get() = int("autoVolumeStrength", 50).coerceIn(0, 100)
        set(v) = p.edit().putInt("autoVolumeStrength", v).apply()

    /** 訳す先の言語（targetLang）で話された声は、訳さず読み上げもしない。 */
    var skipOwnLanguage: Boolean
        get() = bool("skipOwnLanguage", true)
        set(v) = p.edit().putBoolean("skipOwnLanguage", v).apply()

    var voiceMode: VoiceMode
        get() = runCatching { VoiceMode.valueOf(p.getString("voiceMode", VoiceMode.MATCH_SPEAKER.name)!!) }.getOrDefault(VoiceMode.MATCH_SPEAKER)
        set(v) = p.edit().putString("voiceMode", v.name).apply()

    /** 訳の一貫性のためにプロンプトへ含める直前の訳の数 */
    var historyTurns: Int
        get() = int("historyTurns", 2).coerceIn(0, 8)
        set(v) = p.edit().putInt("historyTurns", v).apply()

    var asrThreads: Int
        get() = int("asrThreads", 2).coerceIn(1, 8)
        set(v) = p.edit().putInt("asrThreads", v).apply()

    var llmThreads: Int
        get() = int("llmThreads", 4).coerceIn(1, 8)
        set(v) = p.edit().putInt("llmThreads", v).apply()

    /** 翻訳の参考情報（場面の説明など） */
    var context: String
        get() = str("context", "")
        set(v) = p.edit().putString("context", v).apply()

    /** 用語集。1行に「原語 => 訳語」 */
    var glossary: String
        get() = str("glossary", "")
        set(v) = p.edit().putString("glossary", v).apply()

    var defaultTarget: AgentTarget
        get() = enum("defaultTarget", AgentTarget.CLAUDE)
        set(v) = p.edit().putString("defaultTarget", v.name).apply()

    fun route(t: AgentTarget): AgentRoute =
        enum("route_${t.name}", AgentRoute.AUTO)

    fun setRoute(t: AgentTarget, r: AgentRoute) = p.edit().putString("route_${t.name}", r.name).apply()

    /** 使う人が足した呼び名（読点区切りの入力のまま）。既定は空。 */
    fun extraNames(t: AgentTarget): String = str("names_${t.name}", "")

    fun setExtraNames(t: AgentTarget, v: String) = p.edit().putString("names_${t.name}", v).apply()

    fun extraNamesMap(): Map<AgentTarget, List<String>> =
        AgentTarget.entries.associateWith { AgentRouter.parseNames(extraNames(it)) }

    var speakAgentReply: Boolean
        get() = bool("speakAgentReply", true)
        set(v) = p.edit().putBoolean("speakAgentReply", v).apply()

    /** Termux 側の受け口スクリプト（README の手順で置く） */
    var termuxScript: String
        get() = str("termuxScript", "/data/data/com.termux/files/home/bin/eyewear-ask")
        set(v) = p.edit().putString("termuxScript", v).apply()

    /** 自動操作で返事を待つ最長秒数 */
    var automationTimeoutSec: Int
        get() = int("automationTimeoutSec", 120).coerceAtLeast(10)
        set(v) = p.edit().putInt("automationTimeoutSec", v).apply()

    /** 自動操作のあと元の画面（ホーム）に戻すか */
    var automationGoHome: Boolean
        get() = bool("automationGoHome", true)
        set(v) = p.edit().putBoolean("automationGoHome", v).apply()

    /**
     * 翻訳を止めたら、翻訳の書き起こしと翻訳モデルをメモリから外すか。
     * 外すと合わせて約1.5GB空くが、次に翻訳を始めるときに読み込み直す時間がかかる。
     */
    var releaseTranslateModelsOnStop: Boolean
        get() = bool("releaseTranslateModelsOnStop", true)
        set(v) = p.edit().putBoolean("releaseTranslateModelsOnStop", v).apply()

    /** エージェント用の大きい書き起こしモデルを使わなくなってから外すまでの分数。0 で外さない。 */
    var unloadAgentAsrAfterMin: Int
        get() = int("unloadAgentAsrAfterMin", 10).coerceAtLeast(0)
        set(v) = p.edit().putInt("unloadAgentAsrAfterMin", v).apply()

    /**
     * メディアボタン（再生/一時停止）でエージェントを呼ぶか。
     * 入れると音楽アプリより先にこのアプリがボタンを受け取るので、既定は切ってある。
     */
    var mediaButtonForAgent: Boolean
        get() = bool("mediaButtonForAgent", false)
        set(v) = p.edit().putBoolean("mediaButtonForAgent", v).apply()

    /** ロック画面のままでもメガネのダブルタップを受け付けるか */
    var showWhenLocked: Boolean
        get() = bool("showWhenLocked", true)
        set(v) = p.edit().putBoolean("showWhenLocked", v).apply()

    var glassesMicMethod: GlassesMicMethod
        get() = runCatching { GlassesMicMethod.valueOf(str("glassesMicMethod", "AUTO")) }.getOrDefault(GlassesMicMethod.AUTO)
        set(v) = p.edit().putString("glassesMicMethod", v.name).apply()

    /**
     * スマホのマイクで聞くときも、メガネのダブルタップ（音声アシスタント）にすぐ応えるか。
     * Android は応えがないと5秒間つぎの呼び出しを受け付けない。応えると通話用経路が一瞬開く。
     */
    var ackHeadsetWithPhoneMic: Boolean
        get() = bool("ackHeadsetWithPhoneMic", false)
        set(v) = p.edit().putBoolean("ackHeadsetWithPhoneMic", v).apply()

    /** メガネの Bluetooth アドレス。空ならペアリング済みの中から名前に Eyewear を含むものを使う */
    var glassesAddress: String
        get() = str("glassesAddress", "")
        set(v) = p.edit().putString("glassesAddress", v).apply()

    var glassesProfile: EyewearProfile
        get() = runCatching { EyewearProfile.valueOf(str("glassesProfile", "EVIAN")) }.getOrDefault(EyewearProfile.EVIAN)
        set(v) = p.edit().putString("glassesProfile", v.name).apply()

    var sppChannel: SppChannel
        get() = runCatching { SppChannel.valueOf(str("sppChannel", "AUTO")) }.getOrDefault(SppChannel.AUTO)
        set(v) = p.edit().putString("sppChannel", v.name).apply()

    /** メガネの返事を待つミリ秒（1回の問い合わせごと） */
    var glassesReplyMs: Int
        get() = int("glassesReplyMs", 800).coerceIn(200, 5000)
        set(v) = p.edit().putInt("glassesReplyMs", v).apply()

    // ---------- オンライン翻訳 ----------

    var translateEngine: TranslateEngine
        get() = runCatching { TranslateEngine.valueOf(p.getString("translateEngine", TranslateEngine.DEVICE.name)!!) }.getOrDefault(TranslateEngine.DEVICE)
        set(v) = p.edit().putString("translateEngine", v.name).apply()

    /** 有料枠で使う API。 */
    var paidProvider: OnlineProvider
        get() = runCatching { OnlineProvider.valueOf(p.getString("paidProvider", OnlineProvider.GEMINI.name)!!) }.getOrDefault(OnlineProvider.GEMINI)
        set(v) = p.edit().putString("paidProvider", v.name).apply()

    /** オンラインで繋がらない・鍵が違う・上限に達したとき、端末の翻訳に切り替えるか。 */
    var onlineFallback: Boolean
        get() = bool("onlineFallback", true)
        set(v) = p.edit().putBoolean("onlineFallback", v).apply()

    /** OpenAI で原文の文字も受け取るか（書き起こしに別の料金がかかる）。 */
    var openAiSourceTranscript: Boolean
        get() = bool("openAiSourceTranscript", false)
        set(v) = p.edit().putBoolean("openAiSourceTranscript", v).apply()

    /** API キーは暗号化して別の場所に置く（[SecretStore]）。画面には保存済みかどうかだけ出す。 */
    fun apiKey(name: String): String? = secrets.get(name)
    fun hasApiKey(name: String): Boolean = secrets.has(name)
    /** キーを保存した結果。[saved] が false なら保存していない。[message] は画面に出す知らせ（なければ null）。 */
    data class KeySave(val saved: Boolean, val message: String? = null)

    /**
     * キーを保存する。
     * 貼り付けで混じりやすい空白や見えない文字は取り除き、それ以外の半角英数記号でない文字が残るものははねる
     * （通信のヘッダーに入れられず、エラーの文面にキーが出てしまうため）。
     */
    fun setApiKey(name: String, value: String?): KeySave {
        if (value.isNullOrBlank()) { secrets.put(name, null); return KeySave(false) }
        val cleaned = value.filterNot { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }
        if (cleaned.isEmpty() || cleaned.any { it.code !in 0x21..0x7e }) {
            return KeySave(false, "キーに使えない文字（全角文字など）が入っています。貼り付け直してください")
        }
        return when (secrets.put(name, cleaned)) {
            SecretStore.PutResult.OK -> KeySave(true)
            SecretStore.PutResult.FAILED -> KeySave(false, "端末の鍵でキーを暗号化できませんでした。もう一度試してください")
            SecretStore.PutResult.KEY_RESET -> KeySave(true, "保存しました。端末の鍵が壊れていたので作り直しました。ほかに入れていたキーは読めなくなったので、入れ直してください")
        }
    }

    /** 今日オンラインに送った音・受け取った音の秒数と、料金の目安（米ドル、有料枠のぶんだけ）。 */
    data class OnlineDay(val day: String, val inputSec: Double, val outputSec: Double, val costUsd: Double)

    fun onlineToday(): OnlineDay {
        val today = LocalDate.now().toString()
        if (p.getString("onlineDay", null) != today) return OnlineDay(today, 0.0, 0.0, 0.0)
        return OnlineDay(
            today,
            p.getFloat("onlineInputSec", 0f).toDouble(),
            p.getFloat("onlineOutputSec", 0f).toDouble(),
            p.getFloat("onlineCostUsd", 0f).toDouble(),
        )
    }

    @Synchronized fun addOnlineUsage(inputSec: Double, outputSec: Double, costUsd: Double) {
        val d = onlineToday()
        p.edit()
            .putString("onlineDay", d.day)
            .putFloat("onlineInputSec", (d.inputSec + inputSec).toFloat())
            .putFloat("onlineOutputSec", (d.outputSec + outputSec).toFloat())
            .putFloat("onlineCostUsd", (d.costUsd + costUsd).toFloat())
            .apply()
    }

    /** 端末の翻訳で、話し終わりとみなす無音の長さ（ミリ秒）。短いほど早く訳し始めるが、文の途中で切れやすい。 */
    var segmentSilenceMs: Int
        get() = int("segmentSilenceMs", 500).coerceAtLeast(100)
        set(v) = p.edit().putInt("segmentSilenceMs", v).apply()

    // ---------- 書き出しと読み込み ----------

    /**
     * 設定を JSON にする。[includeKeys] なら API キーも平文で入れる（ファイルを持っている人は誰でも使える）。
     * 今日の利用量の記録は設定ではないので入れない。
     */
    fun exportBackup(includeKeys: Boolean): String {
        val keys = if (includeKeys) ApiKeys.ALL.mapNotNull { n -> secrets.get(n)?.let { n to it } }.toMap() else null
        return SettingsBackup.encode(p.all.filterKeys { it !in NOT_EXPORTED }, keys, LocalDateTime.now().withNano(0).toString())
    }

    /** 読み込みの結果。 */
    data class ImportResult(val settings: Int, val keysSaved: Int, val keysFailed: Int, val skipped: Int)

    /**
     * [exportBackup] で書いた JSON を読み込む。ファイルにある設定だけを上書きし、ファイルにない設定はそのまま残す。
     * キーは、このアプリが使う名前のものだけを端末の鍵で暗号化して保存する。
     * @throws SettingsBackup.BadFile このアプリの設定ファイルでないとき（何も変えない）
     */
    fun importBackup(text: String): ImportResult {
        val parsed = SettingsBackup.decode(text)
        val e = p.edit()
        var n = 0
        val current = p.all
        var skippedType = 0
        for ((name, v) in parsed.settings) {
            if (name in NOT_EXPORTED) continue
            // 今ある値と型が違うものは入れない（別の版のファイルや手で直したファイルで、読むときに困らないように）
            val now = current[name]
            if (now != null && !sameType(now, v)) { skippedType++; continue }
            when (v) {
                is String -> e.putString(name, v)
                is Boolean -> e.putBoolean(name, v)
                is Int -> e.putInt(name, v)
                is Long -> e.putLong(name, v)
                is Float -> e.putFloat(name, v)
                is Set<*> -> e.putStringSet(name, v.filterIsInstance<String>().toSet())
                else -> continue
            }
            n++
        }
        e.commit()
        var saved = 0
        var failed = 0
        for ((name, key) in parsed.keys) {
            if (name !in ApiKeys.ALL) { failed++; continue }
            if (setApiKey(name, key).saved) saved++ else failed++
        }
        return ImportResult(n, saved, failed, parsed.skipped + skippedType)
    }

    private fun sameType(a: Any, b: Any): Boolean = when (a) {
        is String -> b is String
        is Boolean -> b is Boolean
        is Int -> b is Int
        is Long -> b is Long
        is Float -> b is Float
        is Set<*> -> b is Set<*>
        else -> false
    }

    /** 読み込んだあと画面を描き直すので、その知らせを一度だけ渡すための置き場。 */
    var lastImportNote: String?
        get() = runCatching { p.getString("lastImportNote", null) }.getOrNull()
        set(v) { p.edit().putString("lastImportNote", v).commit() }

    fun takeImportNote(): String? = lastImportNote?.also { lastImportNote = null }

    fun glossaryEntries(): List<PlamoPrompt.GlossaryEntry> =
        glossary.lines().mapNotNull { line ->
            val parts = line.split("=>")
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank())
                PlamoPrompt.GlossaryEntry(parts[0].trim(), parts[1].trim()) else null
        }

    companion object {
        /** 設定を置く SharedPreferences の名前（翻訳中の設定の変わり目を見張るときにも使う） */
        const val PREFS_NAME = "settings"
        /** 追いつく最大の速さの範囲（％）。日本語の聴取実験では3倍速が実用の限界とされる（NHK 技研）。 */
        const val MIN_CATCH_UP_RATE = 100
        const val MAX_CATCH_UP_RATE = 300
    }
}

/** 書き出さない記録（設定ではない）。 */
private val NOT_EXPORTED = setOf("onlineDay", "onlineInputSec", "onlineOutputSec", "onlineCostUsd", "lastImportNote")

/** API キーの保存名。 */
object ApiKeys {
    const val GEMINI_FREE = "geminiFreeKey"
    const val GEMINI_PAID = "geminiPaidKey"
    const val OPENAI = "openAiKey"
    val ALL = listOf(GEMINI_FREE, GEMINI_PAID, OPENAI)
}
