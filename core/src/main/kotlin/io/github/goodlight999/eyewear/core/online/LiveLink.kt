package io.github.goodlight999.eyewear.core.online

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** 1本の接続。音を送り、届いたことを [LiveEvent] で返す。 */
interface LiveLink {
    fun sendAudio(pcm: ByteArray)
    fun endOfSpeech()
    /** 送り終えた分の訳を受け取ってから閉じる。 */
    fun close()
    /** すぐ切る。 */
    fun cancel()
}

/** 接続を作る。[onEvent] は接続のスレッドから呼ばれる。 */
fun interface LinkFactory {
    fun open(onEvent: (LiveEvent) -> Unit): LiveLink
}

/**
 * OkHttp の WebSocket で繋ぐ。設定を送り、受け付けられる（[LiveEvent.Ready]）までは音を手元にためておく。
 * 終わりの知らせ（失敗・切断・閉じ終わり）は1回だけ出す。
 */
class WebSocketLink(
    client: OkHttpClient,
    private val protocol: LiveProtocol,
    private val cfg: LiveConfig,
    private val onEvent: (LiveEvent) -> Unit,
    /** きれいに閉じるのを待つ最長ミリ秒。 */
    private val closeWaitMs: Long = 15_000,
    /** 繋いでから設定を受け付けられる（Ready）まで待つ最長ミリ秒。来なければ失敗にする。 */
    private val readyWaitMs: Long = 20_000,
) : LiveLink {
    private val lock = Any()
    private var ready = false
    private var ended = false
    private var closing = false
    /** 受け付けられる前に送ろうとした文面と、そのうちの音の長さ（バイト）。 */
    private val pending = ArrayDeque<Pair<String, Int>>()
    private var pendingAudioBytes = 0L
    private val ws: WebSocket
    private var readyTimer: ScheduledFuture<*>? = null
    @Volatile private var closeTimer: ScheduledFuture<*>? = null

    init {
        val req = Request.Builder().url(protocol.url).apply {
            protocol.headers.forEach { (k, v) -> header(k, v) }
        }.build()
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(protocol.setup(cfg))
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

            // Gemini は文面をバイナリのフレームで送ってくることがある
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                finish(remoteClosed(code, reason))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                finish(remoteClosed(code, reason))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (closing) { finish(LiveEvent.Closed); return }
                val body = runCatching { response?.body?.string() }.getOrNull()?.take(500)
                val msg = listOfNotNull(response?.message?.takeIf { it.isNotBlank() }, body?.takeIf { it.isNotBlank() }, t.message)
                    .joinToString(" ").ifBlank { t.javaClass.simpleName }
                finish(protocol.failure(response?.code, msg))
            }
        })
        // 開いたのに設定への返事が来ないまま、音をためて待ち続けないように
        readyTimer = timers.schedule({
            // 返事が来ていないことの確かめと終わりの印を、同じ鍵の中で済ませる（入れ違いで届いた Ready と争わない）
            val stuck = synchronized(lock) {
                if (!ready && !ended && !closing) { ended = true; pending.clear(); true } else false
            }
            if (stuck) {
                onEvent(LiveEvent.Failed(FailKind.SERVER, "設定への返事がありませんでした"))
                ws.cancel()
            }
        }, readyWaitMs, TimeUnit.MILLISECONDS)
    }

    /** 向こうから閉じられたとき。こちらが閉じたのでなければ、正常な閉じ方でも失敗として数える（繋ぎ直しの嵐を防ぐ）。 */
    private fun remoteClosed(code: Int, reason: String): LiveEvent {
        if (closing) return LiveEvent.Closed
        val e = protocol.closedBy(code, reason)
        if (e != LiveEvent.Closed) return e
        // 正常な閉じ方でも、理由に鍵の誤りや上限が書いてあればそれとして扱う
        val k = classify(null, reason)
        return LiveEvent.Failed(if (k == FailKind.AUTH || k == FailKind.QUOTA) k else FailKind.SERVER, reason.ifBlank { "向こうが接続を閉じました（$code）" })
    }

    private fun handle(text: String) {
        for (e in protocol.parse(text)) {
            when (e) {
                LiveEvent.Ready -> {
                    val first = synchronized(lock) {
                        if (ready || ended) false else {
                            ready = true
                            while (pending.isNotEmpty()) ws.send(pending.removeFirst().first)
                            pendingAudioBytes = 0
                            true
                        }
                    }
                    if (first) onEvent(e)
                }
                is LiveEvent.Failed -> { ws.cancel(); finish(e) }
                LiveEvent.Closed -> {
                    ws.close(1000, null)
                    finish(if (closing) e else LiveEvent.Failed(FailKind.SERVER, "向こうがセッションを閉じました"))
                }
                // 終わったあとに届いた訳などは流さない
                else -> if (!synchronized(lock) { ended }) onEvent(e)
            }
        }
    }

    private fun finish(e: LiveEvent) {
        synchronized(lock) {
            if (ended) return
            ended = true
            pending.clear()
        }
        readyTimer?.cancel(false)
        closeTimer?.cancel(false)
        onEvent(e)
    }

    private fun send(msg: String, audioBytes: Int = 0) {
        synchronized(lock) {
            if (ended || closing) return
            if (ready) { ws.send(msg); return }
            pending.addLast(msg to audioBytes)
            pendingAudioBytes += audioBytes
            // 繋がるまでにためるのは、送り直す溜めの上限＋受け付けを待つ最長の時間まで（古いものから捨てる）
            val limit = protocol.inputRate * 2L * (OnlineTranslator.MAX_RING_MS / 1000 + 25)
            while (pendingAudioBytes > limit && pending.size > 1) {
                pendingAudioBytes -= pending.removeFirst().second
            }
        }
    }

    override fun sendAudio(pcm: ByteArray) = send(protocol.audio(pcm), pcm.size)

    override fun endOfSpeech() { protocol.endOfSpeech()?.let { send(it) } }

    override fun close() {
        val msg = protocol.closing()
        synchronized(lock) {
            if (ended || closing) return
            closing = true
            if (msg == null || !ready) ws.close(1000, "done") else ws.send(msg)
        }
        // 向こうが閉じ終わりを返さないときは待ちきれずに切る
        val t = timers.schedule({ if (synchronized(lock) { !ended }) { ws.cancel(); finish(LiveEvent.Closed) } }, closeWaitMs, TimeUnit.MILLISECONDS)
        // 閉じ終わりがもう届いていれば、見張りは要らない（届いていなければ finish が取り消す）
        if (synchronized(lock) { ended }) t.cancel(false) else closeTimer = t
    }

    override fun cancel() {
        synchronized(lock) { closing = true }
        ws.cancel()
        finish(LiveEvent.Closed)
    }

    companion object {
        /** 時間切れの見張り（すべての接続で1本のスレッドを使い回す）。 */
        private val timers = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "live-link-timer").apply { isDaemon = true }
        }

        /** 翻訳用の OkHttp。WebSocket は読み取りの時間切れを使わない（音が届かない時間がある）。 */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        fun factory(client: OkHttpClient, protocol: LiveProtocol, cfg: LiveConfig) =
            LinkFactory { onEvent -> WebSocketLink(client, protocol, cfg, onEvent) }

        private val shared by lazy { defaultClient() }

        /** アプリから使う入口（OkHttp の型をアプリに見せない）。接続はアプリ全体で1つの OkHttp を使い回す。 */
        fun connector(protocol: LiveProtocol, cfg: LiveConfig): LinkFactory = factory(shared, protocol, cfg)
    }
}
