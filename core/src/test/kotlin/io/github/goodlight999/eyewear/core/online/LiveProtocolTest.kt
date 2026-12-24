package io.github.goodlight999.eyewear.core.online

import com.google.gson.JsonParser
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveProtocolTest {
    private fun json(s: String) = JsonParser.parseString(s).asJsonObject

    @Test
    fun geminiSetupFollowsTheTranslateGuide() {
        val p = GeminiLiveProtocol("KEY")
        val o = json(p.setup(LiveConfig(targetLang = "ja"))).getAsJsonObject("setup")
        assertEquals("models/gemini-4-live-translate", o["model"].asString)
        // 書き起こしは setup の直下、訳す先は generationConfig の中（Gemini 4 の手引きの形）
        assertTrue(o.has("inputAudioTranscription"))
        assertTrue(o.has("outputAudioTranscription"))
        val g = o.getAsJsonObject("generationConfig")
        assertEquals("AUDIO", g.getAsJsonArray("responseModalities")[0].asString)
        val t = g.getAsJsonObject("translationConfig")
        assertEquals("ja", t["targetLanguageCode"].asString)
        assertFalse(t["echoTargetLanguage"].asBoolean)
        assertFalse(g.has("speechConfig"))
        assertFalse(o.has("systemInstruction"))
        assertEquals("KEY", p.headers["x-goog-api-key"])
        assertFalse("KEY" in p.url)
    }

    @Test
    fun geminiSetupCarriesVoiceAndInstructions() {
        val p = GeminiLiveProtocol("KEY")
        val o = json(p.setup(LiveConfig("zh-hant", echoTargetLanguage = true, voiceName = "Kore", instructions = "Glossary: A => B", sourceTranscript = false)))
            .getAsJsonObject("setup")
        assertFalse(o.has("inputAudioTranscription"))
        val g = o.getAsJsonObject("generationConfig")
        assertEquals("zh-Hant", g.getAsJsonObject("translationConfig")["targetLanguageCode"].asString)
        assertTrue(g.getAsJsonObject("translationConfig")["echoTargetLanguage"].asBoolean)
        assertEquals("Kore", g.getAsJsonObject("speechConfig").getAsJsonObject("voiceConfig").getAsJsonObject("prebuiltVoiceConfig")["voiceName"].asString)
        assertEquals("Glossary: A => B", o.getAsJsonObject("systemInstruction").getAsJsonArray("parts")[0].asJsonObject["text"].asString)
    }

    @Test
    fun geminiAudioMessage() {
        val p = GeminiLiveProtocol("K")
        val a = json(p.audio(byteArrayOf(1, 2, 3, 4))).getAsJsonObject("realtimeInput").getAsJsonObject("audio")
        assertEquals("audio/pcm;rate=16000", a["mimeType"].asString)
        assertEquals(listOf<Byte>(1, 2, 3, 4), Base64.getDecoder().decode(a["data"].asString).toList())
        assertTrue(json(p.endOfSpeech()).getAsJsonObject("realtimeInput")["audioStreamEnd"].asBoolean)
        assertNull(p.closing())
    }

    @Test
    fun geminiParsesServerMessages() {
        val p = GeminiLiveProtocol("K")
        assertEquals(listOf<LiveEvent>(LiveEvent.Ready), p.parse("""{"setupComplete":{}}"""))
        val audio = Base64.getEncoder().encodeToString(byteArrayOf(9, 8, 7, 6))
        val ev = p.parse(
            """{"serverContent":{"inputTranscription":{"text":"Hello","languageCode":"en"},
               "outputTranscription":{"text":"こんにちは"},
               "modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$audio"}}]},
               "turnComplete":true}}""",
        )
        assertEquals(LiveEvent.SourceText("Hello"), ev[0])
        assertEquals(LiveEvent.TranslatedText("こんにちは"), ev[1])
        val a = assertIs<LiveEvent.Audio>(ev[2])
        assertEquals(24_000, a.sampleRate)
        assertEquals(listOf<Byte>(9, 8, 7, 6), a.pcm.toList())
        assertEquals(LiveEvent.TurnComplete, ev[3])
        assertEquals(LiveEvent.GoAway(50.0), p.parse("""{"goAway":{"timeLeft":"50s"}}""").single())
        assertEquals(LiveEvent.Usage(120, 80), p.parse("""{"usageMetadata":{"promptTokenCount":120,"responseTokenCount":80}}""").single())
        // 壊れた文面や知らない文面は無視する
        assertTrue(p.parse("not json").isEmpty())
        assertTrue(p.parse("""{"somethingNew":{}}""").isEmpty())
    }

    @Test
    fun geminiCloseCodes() {
        val p = GeminiLiveProtocol("K")
        assertEquals(LiveEvent.IdleClosed, p.closedBy(1008, "Session closed due to client inactivity."))
        assertEquals(FailKind.AUTH, (p.closedBy(1008, "API key not valid. Please pass a valid API key.") as LiveEvent.Failed).kind)
        assertEquals(FailKind.QUOTA, (p.closedBy(1011, "RESOURCE_EXHAUSTED: You exceeded your current quota") as LiveEvent.Failed).kind)
        assertEquals(FailKind.PROTOCOL, (p.closedBy(1007, "Request contains an invalid argument.") as LiveEvent.Failed).kind)
        assertEquals(FailKind.SERVER, (p.closedBy(1011, "Internal error") as LiveEvent.Failed).kind)
        assertEquals(LiveEvent.Closed, p.closedBy(1000, ""))
        assertEquals(FailKind.AUTH, p.failure(403, "Forbidden").kind)
        assertEquals(FailKind.QUOTA, p.failure(429, "Too Many Requests").kind)
        assertEquals(FailKind.NETWORK, p.failure(null, "Unable to resolve host").kind)
        assertEquals(FailKind.SERVER, p.failure(503, "Service Unavailable").kind)
        // 400 でもキーの誤りの文面なら鍵の問題、ほかの数字の中の 429 は上限扱いにしない
        assertEquals(FailKind.AUTH, p.failure(400, "API key not valid").kind)
        assertEquals(FailKind.SERVER, (p.closedBy(1011, "took 1429ms") as LiveEvent.Failed).kind)
    }

    @Test
    fun openAiSetupAndAudio() {
        val p = OpenAiTranslateProtocol("SK")
        assertEquals("wss://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate", p.url)
        assertEquals("Bearer SK", p.headers["Authorization"])
        assertEquals(24_000, p.inputRate)
        val o = json(p.setup(LiveConfig("zh-hans", sourceTranscript = false)))
        assertEquals("session.update", o["type"].asString)
        val audio = o.getAsJsonObject("session").getAsJsonObject("audio")
        assertEquals("zh", audio.getAsJsonObject("output")["language"].asString)
        assertFalse(audio.getAsJsonObject("input").has("transcription"))
        val withSrc = json(p.setup(LiveConfig("ja", sourceTranscript = true)))
            .getAsJsonObject("session").getAsJsonObject("audio").getAsJsonObject("input")
        assertEquals("gpt-realtime-whisper", withSrc.getAsJsonObject("transcription")["model"].asString)
        val a = json(p.audio(byteArrayOf(5, 6)))
        assertEquals("session.input_audio_buffer.append", a["type"].asString)
        assertEquals("session.close", json(p.closing())["type"].asString)
        assertNull(p.endOfSpeech())
    }

    @Test
    fun openAiParsesEvents() {
        val p = OpenAiTranslateProtocol("SK")
        assertTrue(p.parse("""{"type":"session.created","session":{}}""").isEmpty())
        assertEquals(LiveEvent.Ready, p.parse("""{"type":"session.updated","session":{}}""").single())
        assertEquals(LiveEvent.SourceText("Hi"), p.parse("""{"type":"session.input_transcript.delta","delta":"Hi"}""").single())
        assertEquals(LiveEvent.TranslatedText("やあ"), p.parse("""{"type":"session.output_transcript.delta","delta":"やあ"}""").single())
        val b = Base64.getEncoder().encodeToString(byteArrayOf(1, 2))
        assertEquals(listOf<Byte>(1, 2), assertIs<LiveEvent.Audio>(p.parse("""{"type":"session.output_audio.delta","delta":"$b"}""").single()).pcm.toList())
        // 接続を保つための全くの無音（すべて0）は流さない
        val zeros = Base64.getEncoder().encodeToString(ByteArray(19_200))
        assertTrue(p.parse("""{"type":"session.output_audio.delta","delta":"$zeros"}""").isEmpty())
        assertEquals(LiveEvent.Closed, p.parse("""{"type":"session.closed"}""").single())
        assertEquals(FailKind.QUOTA, assertIs<LiveEvent.Failed>(p.parse("""{"type":"error","error":{"type":"invalid_request_error","code":"insufficient_quota","message":"x"}}""").single()).kind)
        assertEquals(FailKind.AUTH, assertIs<LiveEvent.Failed>(p.parse("""{"type":"error","error":{"code":"invalid_api_key","message":"x"}}""").single()).kind)
        // そのほかのエラーは接続を続ける
        assertIs<LiveEvent.Notice>(p.parse("""{"type":"error","error":{"code":"invalid_event","message":"The 'type' field is missing."}}""").single())
        assertEquals(FailKind.AUTH, p.failure(401, "Unauthorized").kind)
    }
}
