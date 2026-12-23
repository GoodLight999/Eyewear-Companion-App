package io.github.goodlight999.eyewear.core.online

import com.google.gson.JsonParser
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 偽のサーバーを立てて、本物と同じ WebSocket のやり取りで確かめる。 */
class WebSocketLinkTest {
    private val server = MockWebServer()
    private val client = WebSocketLink.defaultClient()

    private val fakes = mutableListOf<FakeServer>()

    @AfterTest
    fun tearDown() {
        // 開いたままの WebSocket があると偽のサーバーが止まらない
        fakes.forEach { f -> runCatching { f.socket?.close(1001, null) } }
        client.dispatcher.cancelAll()
        server.shutdown()
    }

    /** サーバー側。届いた文面を順にためる。 */
    private class FakeServer : WebSocketListener() {
        val received = LinkedBlockingQueue<String>()
        @Volatile var socket: WebSocket? = null
        @Volatile var headers: okhttp3.Headers? = null
        override fun onOpen(webSocket: WebSocket, response: Response) { socket = webSocket; headers = response.request.headers }
        override fun onMessage(webSocket: WebSocket, text: String) { received.put(text) }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { received.put("CLOSE $code") }
        fun next(): String = assertNotNull(received.poll(5, TimeUnit.SECONDS), "サーバーに何も届かなかった")
    }

    private fun wsUrl(path: String) = server.url(path).toString().replaceFirst("http", "ws")

    private class Events {
        val q = LinkedBlockingQueue<LiveEvent>()
        fun next(): LiveEvent = assertNotNull(q.poll(5, TimeUnit.SECONDS), "知らせが来なかった")
        inline fun <reified T : LiveEvent> nextOf(): T {
            while (true) { val e = next(); if (e is T) return e }
        }
    }

    @Test
    fun geminiHandshakeBuffersAudioUntilSetupComplete() {
        val fake = FakeServer().also { fakes += it }
        server.enqueue(MockResponse().withWebSocketUpgrade(fake))
        val ev = Events()
        val p = GeminiLiveProtocol("SECRET", url = wsUrl("/ws"))
        val link = WebSocketLink(client, p, LiveConfig("ja"), ev.q::put)
        // まだ設定を受け付けていないうちに送った音は、手元にためておく
        link.sendAudio(byteArrayOf(1, 2, 3, 4))
        val setup = JsonParser.parseString(fake.next()).asJsonObject
        assertTrue(setup.has("setup"))
        assertEquals("SECRET", server.takeRequest().getHeader("x-goog-api-key"))
        assertTrue(fake.received.isEmpty())
        fake.socket!!.send("""{"setupComplete":{}}""")
        assertEquals(LiveEvent.Ready, ev.next())
        val audio = JsonParser.parseString(fake.next()).asJsonObject
        assertEquals(listOf<Byte>(1, 2, 3, 4), Base64.getDecoder().decode(audio["realtimeInput"].asJsonObject["audio"].asJsonObject["data"].asString).toList())
        // 訳の文字と声が届く（Gemini はバイナリのフレームで送ってくることもある）
        val pcm = Base64.getEncoder().encodeToString(ByteArray(480))
        fake.socket!!.send(okio.ByteString.of(*"""{"serverContent":{"outputTranscription":{"text":"やあ"},"modelTurn":{"parts":[{"inlineData":{"data":"$pcm"}}]}}}""".toByteArray()))
        assertEquals(LiveEvent.TranslatedText("やあ"), ev.next())
        assertEquals(480, assertIs<LiveEvent.Audio>(ev.next()).pcm.size)
        link.endOfSpeech()
        assertTrue(JsonParser.parseString(fake.next()).asJsonObject["realtimeInput"].asJsonObject["audioStreamEnd"].asBoolean)
        // 何も送らないまま120秒たったときの閉じ方
        fake.socket!!.close(1008, "Session closed due to client inactivity.")
        assertEquals(LiveEvent.IdleClosed, ev.nextOf<LiveEvent>().let { if (it is LiveEvent.TurnComplete) ev.next() else it })
    }

    @Test
    fun geminiWrongKeyIsAuth() {
        val fake = FakeServer().also { fakes += it }
        server.enqueue(MockResponse().withWebSocketUpgrade(fake))
        val ev = Events()
        WebSocketLink(client, GeminiLiveProtocol("BAD", url = wsUrl("/ws")), LiveConfig("ja"), ev.q::put)
        fake.next()
        fake.socket!!.close(1008, "API key not valid. Please pass a valid API key.")
        assertEquals(FailKind.AUTH, assertIs<LiveEvent.Failed>(ev.next()).kind)
    }

    @Test
    fun noReplyToSetupBecomesAFailure() {
        val fake = FakeServer().also { fakes += it }
        server.enqueue(MockResponse().withWebSocketUpgrade(fake))
        val ev = Events()
        WebSocketLink(client, GeminiLiveProtocol("K", url = wsUrl("/ws")), LiveConfig("ja"), ev.q::put, readyWaitMs = 500)
        fake.next() // 設定は届くが、返事をしない
        assertEquals(FailKind.SERVER, assertIs<LiveEvent.Failed>(ev.next()).kind)
    }

    @Test
    fun aNormalCloseFromTheServerCountsAsAFailure() {
        val fake = FakeServer().also { fakes += it }
        server.enqueue(MockResponse().withWebSocketUpgrade(fake))
        val ev = Events()
        WebSocketLink(client, GeminiLiveProtocol("K", url = wsUrl("/ws")), LiveConfig("ja"), ev.q::put)
        fake.next()
        fake.socket!!.send("""{"setupComplete":{}}""")
        assertEquals(LiveEvent.Ready, ev.next())
        fake.socket!!.close(1000, "bye")
        assertEquals(FailKind.SERVER, assertIs<LiveEvent.Failed>(ev.next()).kind)
    }

    @Test
    fun handshakeRefusedIsClassified() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Incorrect API key provided"}}"""))
        val ev = Events()
        WebSocketLink(client, OpenAiTranslateProtocol("BAD", base = wsUrl("/v1/realtime/translations")), LiveConfig("ja"), ev.q::put)
        assertEquals(FailKind.AUTH, assertIs<LiveEvent.Failed>(ev.next()).kind)
        server.enqueue(MockResponse().setResponseCode(429))
        val ev2 = Events()
        WebSocketLink(client, OpenAiTranslateProtocol("K", base = wsUrl("/v1/realtime/translations")), LiveConfig("ja"), ev2.q::put)
        assertEquals(FailKind.QUOTA, assertIs<LiveEvent.Failed>(ev2.next()).kind)
    }

    @Test
    fun openAiSessionFlowAndGracefulClose() {
        val fake = FakeServer().also { fakes += it }
        server.enqueue(MockResponse().withWebSocketUpgrade(fake))
        val ev = Events()
        val p = OpenAiTranslateProtocol("SK", base = wsUrl("/v1/realtime/translations"))
        val link = WebSocketLink(client, p, LiveConfig("ja", sourceTranscript = false), ev.q::put)
        val req = server.takeRequest()
        assertEquals("Bearer SK", req.getHeader("Authorization"))
        assertEquals("gpt-realtime-translate", req.requestUrl?.queryParameter("model"))
        assertEquals("session.update", JsonParser.parseString(fake.next()).asJsonObject["type"].asString)
        fake.socket!!.send("""{"type":"session.created","session":{}}""")
        fake.socket!!.send("""{"type":"session.updated","session":{}}""")
        assertEquals(LiveEvent.Ready, ev.next())
        link.sendAudio(ByteArray(9600))
        assertEquals("session.input_audio_buffer.append", JsonParser.parseString(fake.next()).asJsonObject["type"].asString)
        fake.socket!!.send("""{"type":"session.output_transcript.delta","delta":"こんにちは"}""")
        assertEquals(LiveEvent.TranslatedText("こんにちは"), ev.next())
        // 閉じるときは session.close を送り、向こうの session.closed を待つ
        link.close()
        assertEquals("session.close", JsonParser.parseString(fake.next()).asJsonObject["type"].asString)
        fake.socket!!.send("""{"type":"session.closed"}""")
        assertEquals(LiveEvent.Closed, ev.next())
        // 閉じたあとに送ろうとしても何も起きない
        link.sendAudio(ByteArray(10))
        assertTrue(fake.next().startsWith("CLOSE"))
    }

    @Test
    fun endToEndThroughTheTranslator() {
        // 偽の Gemini に、話し声のあいだだけ音が流れることを確かめる
        val fake = FakeServer().also { fakes += it }
        server.enqueue(MockResponse().withWebSocketUpgrade(fake))
        val ev = Events()
        val p = GeminiLiveProtocol("K", url = wsUrl("/ws"))
        var now = 0L
        val t = OnlineTranslator(p, WebSocketLink.factory(client, p, LiveConfig("ja")), ev.q::put, clock = { now })
        repeat(50) { t.feed(FloatArray(512), false); now += 32 }
        assertEquals(0, server.requestCount)
        repeat(20) { t.feed(FloatArray(512) { 0.1f }, true); now += 32 }
        assertTrue(JsonParser.parseString(fake.next()).asJsonObject.has("setup"))
        fake.socket!!.send("""{"setupComplete":{}}""")
        assertEquals(LiveEvent.Ready, ev.next())
        var chunks = 0
        while (true) {
            val m = fake.received.poll(1, TimeUnit.SECONDS) ?: break
            if ("realtimeInput" in m) chunks++
        }
        // 直前の約1.5秒＋話し声の0.64秒を、100ミリ秒ずつ
        assertTrue(chunks in 19..22, "$chunks")
        t.stop()
    }
}
