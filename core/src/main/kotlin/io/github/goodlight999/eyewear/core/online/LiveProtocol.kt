package io.github.goodlight999.eyewear.core.online

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Base64

/** オンライン翻訳の相手。 */
enum class OnlineProvider(val label: String) {
    GEMINI("Gemini Live Translate"),
    OPENAI("OpenAI Realtime Translate"),
}

/** 1回の接続で使う翻訳の設定。 */
data class LiveConfig(
    /** 訳す先の言語（アプリの言語コード。ja, en, zh-hans など）。 */
    val targetLang: String,
    /** 訳す先の言語で話された声も、そのまま言い直させるか（false なら黙る）。Gemini だけ。 */
    val echoTargetLanguage: Boolean = false,
    /** 読み上げの声の名前（Gemini の用意された声）。null なら話している人の声に似せる。 */
    val voiceName: String? = null,
    /** 訳し方の指示（場面・用語集・文体）。Gemini だけ。 */
    val instructions: String? = null,
    /** 原文の文字も受け取るか（OpenAI では書き起こしに別の料金がかかる）。 */
    val sourceTranscript: Boolean = true,
)

/** 失敗の種類。AUTH・QUOTA・PROTOCOL は繋ぎ直しても直らない。 */
enum class FailKind(val fatal: Boolean) {
    AUTH(true),
    QUOTA(true),
    PROTOCOL(true),
    NETWORK(false),
    SERVER(false),
}

/** サーバーから届いたこと（と、接続が切れたこと）。 */
sealed interface LiveEvent {
    /** 設定を受け付け、音を送ってよくなった。 */
    data object Ready : LiveEvent
    /** 原文の文字（途中の断片）。 */
    data class SourceText(val text: String) : LiveEvent
    /** 訳の文字（途中の断片）。 */
    data class TranslatedText(val text: String) : LiveEvent
    /** 訳の声（PCM 16bit モノラル、リトルエンディアン）。 */
    class Audio(val pcm: ByteArray, val sampleRate: Int) : LiveEvent
    /** ひと区切りの訳が出終わった（Gemini の turnComplete）。 */
    data object TurnComplete : LiveEvent
    /** もうすぐ切るので、別の接続に移ってほしい（Gemini の goAway）。 */
    data class GoAway(val secondsLeft: Double?) : LiveEvent
    /** 使った量（Gemini の usageMetadata）。 */
    data class Usage(val promptTokens: Int?, val responseTokens: Int?) : LiveEvent
    /** 接続はそのまま使える知らせ（軽いエラーなど）。 */
    data class Notice(val message: String) : LiveEvent
    /** 何も送らなかったので向こうが切った（Gemini は120秒）。失敗ではない。 */
    data object IdleClosed : LiveEvent
    /** 切れた・繋がらなかった。 */
    data class Failed(val kind: FailKind, val message: String) : LiveEvent
    /** こちらが閉じたあと、きれいに閉じ終わった。 */
    data object Closed : LiveEvent
}

/** 接続先ごとの、送る文面の作り方と届いた文面の読み方。 */
interface LiveProtocol {
    val provider: OnlineProvider
    val url: String
    val headers: Map<String, String>
    /** 送る音の標本化周波数。 */
    val inputRate: Int
    /** 1回に送る音の長さ（ミリ秒）。 */
    val chunkMs: Int
    /** 繋いだ直後に送る設定。 */
    fun setup(cfg: LiveConfig): String
    /** 音を1つ送る文面。[pcm] は [inputRate] の 16bit モノラル。 */
    fun audio(pcm: ByteArray): String
    /** 話し終わりを知らせる文面（なければ null）。 */
    fun endOfSpeech(): String?
    /** きれいに閉じるとき送る文面（なければ null）。 */
    fun closing(): String?
    /** 届いた文面を読む。 */
    fun parse(text: String): List<LiveEvent>
    /** 向こうが閉じたときの意味。 */
    fun closedBy(code: Int, reason: String): LiveEvent
    /** 繋がらなかったときの意味。[httpCode] は WebSocket に上がる前の応答（なければ null）。 */
    fun failure(httpCode: Int?, message: String): LiveEvent.Failed
}

private fun JsonObject.obj(name: String): JsonObject? =
    get(name)?.takeIf { it.isJsonObject }?.asJsonObject

private fun JsonObject.str(name: String): String? =
    get(name)?.takeIf { it.isJsonPrimitive }?.asString

private fun JsonObject.int(name: String): Int? =
    get(name)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }

private fun parseObject(text: String): JsonObject? =
    runCatching { JsonParser.parseString(text) }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject

/** HTTP の応答と文面から、失敗の種類を決める（両社で共通）。 */
internal fun classify(httpCode: Int?, message: String): FailKind {
    val m = message.lowercase()
    return when {
        httpCode == 401 || httpCode == 403 -> FailKind.AUTH
        httpCode == 429 -> FailKind.QUOTA
        // 400 でもキーの誤りを返すことがあるので、文面を先に見る
        "api key" in m || "api_key" in m || "unauthenticated" in m || "permission" in m ||
            "unauthorized" in m || "invalid_api_key" in m -> FailKind.AUTH
        "quota" in m || "resource_exhausted" in m || "resource exhausted" in m ||
            "rate limit" in m || "rate_limit" in m || HTTP_429.containsMatchIn(m) -> FailKind.QUOTA
        httpCode == 400 || httpCode == 404 -> FailKind.PROTOCOL
        httpCode != null && httpCode in 500..599 -> FailKind.SERVER
        httpCode == null -> FailKind.NETWORK
        else -> FailKind.SERVER
    }
}

/** 文面の中の「429」（ほかの数字の一部は除く）。 */
private val HTTP_429 = Regex("(?<![0-9])429(?![0-9])")

/**
 * Gemini Live API の翻訳（gemini-4-live-translate）。
 * 入力は 16kHz、出力は 24kHz。設定は公式の手引き（Live translation with Gemini Live API）の WebSocket の例に合わせる。
 */
class GeminiLiveProtocol(
    private val apiKey: String,
    val model: String = MODEL,
    override val url: String = URL,
) : LiveProtocol {
    override val provider = OnlineProvider.GEMINI
    // キーは URL に載せず、ヘッダーで渡す（URL は記録に残りやすい）
    override val headers: Map<String, String> get() = mapOf("x-goog-api-key" to apiKey)
    override val inputRate = 16_000
    override val chunkMs = 100

    override fun setup(cfg: LiveConfig): String {
        val translation = JsonObject().apply {
            addProperty("targetLanguageCode", geminiLang(cfg.targetLang))
            addProperty("echoTargetLanguage", cfg.echoTargetLanguage)
        }
        val generation = JsonObject().apply {
            add("responseModalities", JsonArray().apply { add("AUDIO") })
            add("translationConfig", translation)
            cfg.voiceName?.let { name ->
                add("speechConfig", JsonObject().apply {
                    add("voiceConfig", JsonObject().apply {
                        add("prebuiltVoiceConfig", JsonObject().apply { addProperty("voiceName", name) })
                    })
                })
            }
        }
        val setup = JsonObject().apply {
            addProperty("model", "models/$model")
            cfg.instructions?.takeIf { it.isNotBlank() }?.let { text ->
                add("systemInstruction", JsonObject().apply {
                    add("parts", JsonArray().apply { add(JsonObject().apply { addProperty("text", text) }) })
                })
            }
            if (cfg.sourceTranscript) add("inputAudioTranscription", JsonObject())
            add("outputAudioTranscription", JsonObject())
            add("generationConfig", generation)
        }
        return JsonObject().apply { add("setup", setup) }.toString()
    }

    override fun audio(pcm: ByteArray): String = JsonObject().apply {
        add("realtimeInput", JsonObject().apply {
            add("audio", JsonObject().apply {
                addProperty("data", Base64.getEncoder().encodeToString(pcm))
                addProperty("mimeType", "audio/pcm;rate=$inputRate")
            })
        })
    }.toString()

    override fun endOfSpeech(): String =
        JsonObject().apply { add("realtimeInput", JsonObject().apply { addProperty("audioStreamEnd", true) }) }.toString()

    override fun closing(): String? = null

    override fun parse(text: String): List<LiveEvent> {
        val o = parseObject(text) ?: return emptyList()
        val out = mutableListOf<LiveEvent>()
        if (o.has("setupComplete")) out += LiveEvent.Ready
        o.obj("goAway")?.let { out += LiveEvent.GoAway(parseDuration(it.str("timeLeft"))) }
        o.obj("usageMetadata")?.let { out += LiveEvent.Usage(it.int("promptTokenCount"), it.int("responseTokenCount")) }
        o.obj("serverContent")?.let { c ->
            c.obj("inputTranscription")?.str("text")?.takeIf { it.isNotEmpty() }?.let { out += LiveEvent.SourceText(it) }
            c.obj("outputTranscription")?.str("text")?.takeIf { it.isNotEmpty() }?.let { out += LiveEvent.TranslatedText(it) }
            c.obj("modelTurn")?.get("parts")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { p ->
                val data = p.takeIf { it.isJsonObject }?.asJsonObject?.obj("inlineData")?.str("data")
                if (data != null) {
                    runCatching { Base64.getDecoder().decode(data) }.getOrNull()
                        ?.takeIf { it.isNotEmpty() }?.let { out += LiveEvent.Audio(it, OUTPUT_RATE) }
                }
            }
            if (c.get("turnComplete")?.let { it.isJsonPrimitive && it.asBoolean } == true) out += LiveEvent.TurnComplete
        }
        o.obj("error")?.let { e ->
            val msg = e.str("message") ?: e.toString()
            out += LiveEvent.Failed(classify(e.int("code"), msg), msg)
        }
        return out
    }

    override fun closedBy(code: Int, reason: String): LiveEvent {
        if (code == 1000) return LiveEvent.Closed
        if ("inactivity" in reason.lowercase()) return LiveEvent.IdleClosed
        val k = classify(null, reason)
        val kind = when {
            k == FailKind.AUTH || k == FailKind.QUOTA -> k
            // 1007 は「送った設定や音の形が正しくない」
            code == 1007 -> FailKind.PROTOCOL
            else -> FailKind.SERVER
        }
        return LiveEvent.Failed(kind, reason.ifBlank { "切断（$code）" })
    }

    override fun failure(httpCode: Int?, message: String) = LiveEvent.Failed(classify(httpCode, message), message)

    companion object {
        const val MODEL = "gemini-4-live-translate"
        const val URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        const val OUTPUT_RATE = 24_000
        /** 無料枠の上限（1分あたりの入力トークン）。公式の rate limits の表から。 */
        const val FREE_TPM = 20_000
        /** 音1秒あたりのトークン（入力・出力とも）。公式の料金表の注から。 */
        const val TOKENS_PER_SECOND = 25
        /** 有料枠の料金（1分あたりの米ドル）。入力の音と出力の音。 */
        const val PAID_INPUT_USD_PER_MIN = 0.0053
        const val PAID_OUTPUT_USD_PER_MIN = 0.0315

        /** アプリの言語コードを Gemini の BCP-47 に直す。 */
        fun geminiLang(code: String): String = when (code.lowercase()) {
            "zh-hans", "zh" -> "zh-Hans"
            "zh-hant" -> "zh-Hant"
            "pt" -> "pt-BR"
            else -> code
        }

        /** "50s" や "1.5s" の形の長さを秒に。 */
        fun parseDuration(s: String?): Double? = s?.trim()?.removeSuffix("s")?.toDoubleOrNull()
    }
}

/**
 * OpenAI の翻訳専用の WebSocket（gpt-realtime-translate）。
 * 入力は 24kHz の PCM16 だけ受け付ける。訳す先の言語で話された声は訳さない（黙る）。
 */
class OpenAiTranslateProtocol(
    private val apiKey: String,
    val model: String = MODEL,
    private val base: String = URL,
) : LiveProtocol {
    override val provider = OnlineProvider.OPENAI
    override val url: String get() = "$base?model=$model"
    override val headers: Map<String, String> get() = mapOf("Authorization" to "Bearer $apiKey")
    override val inputRate = 24_000
    /** 向こうは200ミリ秒ずつ処理するので、同じ長さで送る。 */
    override val chunkMs = 200

    override fun setup(cfg: LiveConfig): String {
        val input = JsonObject().apply {
            if (cfg.sourceTranscript) {
                add("transcription", JsonObject().apply { addProperty("model", TRANSCRIBE_MODEL) })
            }
            // 拾いたいのは装着者ではなく、離れたところにいる相手の声。near_field は口元のマイク（ヘッドセットなど）向けで、
            // 離れた声を雑音として抑えるおそれがあるので far_field にする（公式の説明: far_field はノートPCや会議室のマイク向け）
            add("noise_reduction", JsonObject().apply { addProperty("type", "far_field") })
        }
        val audio = JsonObject().apply {
            add("input", input)
            add("output", JsonObject().apply { addProperty("language", openAiLang(cfg.targetLang)) })
        }
        return JsonObject().apply {
            addProperty("type", "session.update")
            add("session", JsonObject().apply { add("audio", audio) })
        }.toString()
    }

    override fun audio(pcm: ByteArray): String = JsonObject().apply {
        addProperty("type", "session.input_audio_buffer.append")
        addProperty("audio", Base64.getEncoder().encodeToString(pcm))
    }.toString()

    override fun endOfSpeech(): String? = null

    override fun closing(): String = """{"type":"session.close"}"""

    override fun parse(text: String): List<LiveEvent> {
        val o = parseObject(text) ?: return emptyList()
        return when (o.str("type")) {
            "session.updated" -> listOf(LiveEvent.Ready)
            "session.input_transcript.delta" -> o.str("delta")?.takeIf { it.isNotEmpty() }?.let { listOf(LiveEvent.SourceText(it)) }.orEmpty()
            "session.output_transcript.delta" -> o.str("delta")?.takeIf { it.isNotEmpty() }?.let { listOf(LiveEvent.TranslatedText(it)) }.orEmpty()
            // 訳がないあいだも、接続を保つための全くの無音（すべて0）が届くので、それは流さない
            // （流すと再生が遅れていき、騒音の測りも止まる。訳の声の中の間には0でない音が混ざるので削らない）
            "session.output_audio.delta" -> o.str("delta")
                ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
                ?.takeIf { it.isNotEmpty() && it.any { b -> b.toInt() != 0 } }?.let { listOf(LiveEvent.Audio(it, OUTPUT_RATE)) }.orEmpty()
            "session.closed" -> listOf(LiveEvent.Closed)
            "error" -> {
                val e = o.obj("error")
                val code = e?.str("code").orEmpty()
                val msg = e?.str("message") ?: code.ifBlank { "エラー" }
                val kind = when (code) {
                    "insufficient_quota", "rate_limit_exceeded", "billing_hard_limit_reached" -> FailKind.QUOTA
                    "invalid_api_key", "unauthorized" -> FailKind.AUTH
                    else -> null
                }
                // ほとんどのエラーは接続がそのまま使える（公式の説明）。上限と鍵のエラーだけ止める
                listOf(if (kind != null) LiveEvent.Failed(kind, "$code: $msg") else LiveEvent.Notice("$code: $msg"))
            }
            else -> emptyList()
        }
    }

    override fun closedBy(code: Int, reason: String): LiveEvent = when {
        code == 1000 -> LiveEvent.Closed
        else -> {
            val k = classify(null, reason)
            LiveEvent.Failed(if (k == FailKind.NETWORK) FailKind.SERVER else k, reason.ifBlank { "切断（$code）" })
        }
    }

    override fun failure(httpCode: Int?, message: String) = LiveEvent.Failed(classify(httpCode, message), message)

    companion object {
        const val MODEL = "gpt-realtime-translate"
        const val URL = "wss://api.openai.com/v1/realtime/translations"
        const val TRANSCRIBE_MODEL = "gpt-realtime-whisper"
        const val OUTPUT_RATE = 24_000
        /** 料金（1分あたりの米ドル、送った音の長さで数える）。原文の書き起こしは別。 */
        const val USD_PER_MIN = 0.034
        const val TRANSCRIBE_USD_PER_MIN = 0.017

        /** 訳す先に選べる13言語（公式の説明、2026年12月に確かめた）。 */
        val OUTPUT_LANGS = setOf("es", "pt", "fr", "ja", "ru", "zh", "de", "ko", "hi", "id", "vi", "it", "en")

        fun openAiLang(code: String): String = when (code.lowercase()) {
            "zh-hans", "zh-hant" -> "zh"
            else -> code
        }
    }
}
