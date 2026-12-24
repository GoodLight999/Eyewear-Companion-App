package io.github.goodlight999.eyewear.core.online

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 話し声があるあいだだけ音を送るための決まり。
 * 送らない時間は電波も使わず、有料枠なら料金もかからない。無料枠でも、送るのは話し声の前後だけになる。
 */
data class GateParams(
    /** 話し始めに気づく前の音も送る長さ（話し始めを切らない）。 */
    val preRollMs: Int = 1500,
    /**
     * 話し終わってからも送り続ける長さ。そのあと話し終わりを知らせ、向こうに残りの訳をすぐ出させる。
     * 端末の VAD が「話し声でない」と判定するまでに約0.5秒かかるので、実際の話し終わりからは約1.5秒後に知らせる。
     */
    val tailMs: Int = 1000,
    /** 話し声がこの長さ続かなければ接続を閉じる（Gemini は何も送らないと120秒で切る）。 */
    val idleCloseMs: Long = 60_000,
    /** 続けて繋がらなかったらあきらめる回数（繋ぎ直す前に 1, 2, 4, 8 秒と待つので、あきらめるまで約15秒）。 */
    val maxFailures: Int = 5,
    /** 繋がってからこの長さ続けば、失敗の回数を数え直す。 */
    val stableMs: Long = 10_000,
    /** 無料枠の、1分あたりの入力トークンの上限（null なら見ない）。 */
    val freeTpmLimit: Int? = null,
    /** 上限のこの割合で知らせる。 */
    val warnRatio: Double = 0.8,
    /** 上限のこの割合で送るのを止める（下がったら再開する）。 */
    val pauseRatio: Double = 0.95,
)

/**
 * マイクの音（16kHz）を受け取り、話し声の前後だけをオンラインの翻訳に流す。
 * 接続が切れたら次の話し始めで繋ぎ直し、終わりの予告（goAway）が来たら新しい接続に移る。
 * あきらめたとき（鍵が違う・上限・何度も繋がらない）は [LiveEvent.Failed] を1回だけ出す。
 *
 * listener は、マイクのスレッド・接続のスレッド・予約のスレッドなど、いくつかのスレッドから呼ばれる。
 * 状態の鍵（lock）を持ったまま呼ぶことはない（訳の順番を守る鍵 outLock だけは持ったまま呼ぶ）。訳（声・文字・区切り）は接続の切り替えをまたいでも届いた順に1つずつ呼ぶが、
 * 知らせ（[LiveEvent.Notice]）は訳と前後することがある。
 * 止めたあとも、送った分の訳は届けば流す（止めた側で使わないなら捨てる）。
 */
class OnlineTranslator(
    private val protocol: LiveProtocol,
    private val factory: LinkFactory,
    private val listener: (LiveEvent) -> Unit,
    private val params: GateParams = GateParams(),
    val usage: OnlineUsage = OnlineUsage(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "online-translate").apply { isDaemon = true }
    },
) {
    private enum class State { IDLE, STREAMING, HOLDING }

    /**
     * [sent] は済んだ（送った・送らないと決めた）か、[delivered] は実際に接続へ渡したか、
     * [speech] はこの音が話し声の途中だったか、[replay] は届いたか分からないので送り直す音か。
     */
    private class Frame(
        val pcm: ByteArray,
        var sent: Boolean,
        val speech: Boolean,
        /** 受け取った時刻（ミリ秒）と長さ。途中の無音を捨てても、話し声との距離を測れるように。 */
        val at: Long,
        val ms: Double,
        var replay: Boolean = false,
        var delivered: Boolean = false,
    )

    private val lock = Any()
    /**
     * 訳（声・文字・区切り）を listener に渡すあいだ持つ鍵。訳はこれを持って1つずつ渡す（接続のスレッドが違っても前後しない）。
     * この鍵を持ったまま [lock] を取ることはあるが、[lock] を持ったままこの鍵は取らない。
     */
    private val outLock = Any()
    private var state = State.IDLE
    private var link: LiveLink? = null
    private var lastSpeechAt = 0L
    /** 黙ったまま、送り直すために繋いだ時刻。 */
    private var replayedAt = 0L
    private var failures = 0
    private var stopped = false
    private var shuttingDown = false
    private var warned = false
    private var pausedForQuota = false
    private var readyAt = 0L
    private var retryAt = 0L
    /** 繋ぎ直しを待つあいだに話し声があった（待ち終えたら、黙っていても繋いで送る）。 */
    private var spokeWhileWaiting = false
    /** 先に繋いでおいた（[warmUp]）接続を、まだ話し声に使っていない。 */
    private var warm = false
    private var warmAt = 0L
    /** いまの接続に話し声を送った。 */
    private var sentSpeech = false
    /** 終わりの予告を受けて、訳の残りを受け取っている古い接続。 */
    private var draining: LiveLink? = null
    /** 古い接続が訳し終えるまで、新しい接続から届いた訳を溜めておく（2つの接続の訳の声が混ざらないように）。 */
    private val held = ArrayList<LiveEvent>()

    /** 溜めた訳を流しているあいだは真。そのあいだに届いた新しい接続の訳も溜めて、順番を守る。 */
    private var replaying = false
    /** 切り替えを終えた古い接続（直近の数本）。打ち切ったあとに遅れて届いた訳は流さない（新しい接続の訳と混ぜない）。 */
    private val retired = ArrayDeque<LiveLink>()
    private val ring = ArrayDeque<Frame>()
    private var ringMs = 0.0
    private val upsampler = if (protocol.inputRate == 24_000) Upsampler16to24() else null
    private val chunker = Chunker(protocol.inputRate * 2 * protocol.chunkMs / 1000)

    /** いま繋がっているか（画面の表示用）。 */
    val connected: Boolean get() = synchronized(lock) { link != null }

    /** いま音を送っているか。 */
    val streaming: Boolean get() = synchronized(lock) { state == State.STREAMING }

    /** 1フレーム（16kHz）と、それが話し声の途中か。 */
    fun feed(frame16k: FloatArray, speech: Boolean) {
        val samples = upsampler?.process(frame16k) ?: frame16k
        val pcm = floatToPcm16(samples)
        val frameMs = samples.size * 1000.0 / protocol.inputRate
        synchronized(lock) {
            if (stopped) return
            val now = clock()
            val f = Frame(pcm, sent = false, speech = speech, at = now, ms = frameMs)
            ring.addLast(f); ringMs += frameMs
            // 直近 preRollMs ぶんだけ残す。繋ぎ直しを待っているあいだは、待つあいだの話し声も落とさないよう長めに残す
            // 繋いだばかりでまだ受け付けられていない（Ready 前の）接続に送った分も、届いたとは限らないので長めに残す
            // 最初の接続でも、受け付けられる前に話し声を送ったなら同じように長めに残す（その接続が受け付けられずに切れても送り直せるように）
            // 送り直す音が残っているあいだも同じ（受け付け済みの接続が切れたときの送り直しは、すぐ話し直したときだけ使う）
            val waiting = (link == null && (now < retryAt || spokeWhileWaiting)) ||
                (link != null && readyAt == 0L && sentSpeech) ||
                ring.any { it.replay && !it.sent && now - it.at <= params.preRollMs + params.tailMs }
            if (!waiting) {
                trimFront(params.preRollMs.toDouble())
            } else if (ringMs > WAIT_RING_MS) {
                // 長く溜まったら、話し声とその前後に入らない無音から捨てる（話し声は残す）。それでも長すぎれば古いものから
                pruneOutsideSpeech()
                trimFront(MAX_RING_MS.toDouble())
            }
            if (speech || (spokeWhileWaiting && link == null && now >= retryAt)) {
                // 黙ったまま送り直しで繋いだときは、そこから黙っている時間を数える（受け付けを待つ前に閉じないように）
                if (speech) lastSpeechAt = now else replayedAt = now
                if (link == null) {
                    // 失敗のあとは少し待ってから繋ぎ直す（待つあいだの音は溜めに残し、繋いだら送る）
                    if (now < retryAt) { spokeWhileWaiting = true; return }
                    spokeWhileWaiting = false
                    link = openLinkSafely() ?: return
                    chunker.reset()
                }
                warm = false
                sentSpeech = true
                if (state != State.STREAMING) dropOutsideSpeech()
                state = State.STREAMING
                sendUnsent()
            } else when (state) {
                State.STREAMING -> {
                    // 話し終わりから tailMs を過ぎた音は送らない（溜めに残し、次に送り始めるときに捨てる）
                    if (now - lastSpeechAt >= params.tailMs) {
                        chunker.drain()?.let { sendChunk(it) }
                        link?.endOfSpeech()
                        state = State.HOLDING
                    } else {
                        sendUnsent()
                    }
                }
                State.HOLDING -> if (now - maxOf(lastSpeechAt, replayedAt) >= params.idleCloseMs) {
                    closeIdle(now)
                    state = State.IDLE
                }
                // 先に繋いでおいた接続も、話し声がないまま idleCloseMs たったら閉じる（音は送っていない）
                State.IDLE -> if (link != null && warm && now - warmAt >= params.idleCloseMs) {
                    closeIdle(now)
                    warm = false
                }
            }
        }
    }

    private fun trimFront(keepMs: Double) {
        while (ring.size > 1) {
            val firstMs = ring.first().ms
            if (ringMs - firstMs < keepMs) break
            ringMs -= firstMs
            ring.removeFirst()
        }
    }

    /** 溜めのうち、話し声の窓（[inWindow]）に入らない音を捨てる。最後の preRollMs は、これからの話し声の前に要るので残す。 */
    private fun pruneOutsideSpeech() {
        val keep = inWindow()
        val lastAt = ring.last().at
        var i = 0
        val it = ring.iterator()
        while (it.hasNext()) {
            val f = it.next()
            if (!keep[i] && lastAt - f.at > params.preRollMs) { it.remove(); ringMs -= f.ms }
            i++
        }
    }

    /** 各音が、話し声の [GateParams.preRollMs] 前から [GateParams.tailMs] 後まで（送り直す音はその前 preRollMs も）に入るか。 */
    private fun inWindow(): BooleanArray {
        val n = ring.size
        val keep = BooleanArray(n)
        var nextAnchorAt = Long.MAX_VALUE
        for (i in n - 1 downTo 0) {
            val f = ring[i]
            if (f.speech || f.replay) { keep[i] = true; nextAnchorAt = f.at }
            else if (nextAnchorAt != Long.MAX_VALUE && nextAnchorAt - f.at <= params.preRollMs) keep[i] = true
        }
        var speechEnd = Double.NEGATIVE_INFINITY
        for (i in 0 until n) {
            val f = ring[i]
            if (f.speech) speechEnd = f.at + f.ms
            else if (f.at + f.ms - speechEnd <= params.tailMs) keep[i] = true
        }
        return keep
    }

    /** 黙っているので、こちらから接続を閉じる。しばらく安定していた接続なら、それまでの失敗は数えない。 */
    private fun closeIdle(now: Long) {
        if (readyAt != 0L && now - readyAt >= params.stableMs) failures = 0
        link?.close(); link = null
        readyAt = 0L
    }

    /**
     * 翻訳を始めたときに、先に繋いでおく（音は送らない）。最初の一言で、繋いで設定を受け付けてもらうのを待たずに済む。
     * 話し声がないまま [GateParams.idleCloseMs] たてば閉じる。失敗しても、次に話し始めたときに繋ぎ直す。
     */
    fun warmUp() {
        synchronized(lock) {
            if (stopped || link != null) return
            link = openLinkSafely() ?: return
            chunker.reset()
            warm = true
            warmAt = clock()
        }
    }

    /**
     * 送り始めるとき、まだ送っていない音のうち、話し声の [GateParams.preRollMs] 前から [GateParams.tailMs] 後まで
     * （送り直す音はその前 preRollMs も）に入らないものは送らない。溜めを長めに残しているあいだ
     * （受け付けを待つ・繋ぎ直しを待つ）に溜まった無音を、まとめて送らないため。送らないと決めた音は送り直さない。
     */
    private fun dropOutsideSpeech() {
        if (ring.isEmpty()) return
        val keep = inWindow()
        for (i in ring.indices) if (!ring[i].sent && !keep[i]) ring[i].sent = true
    }

    private fun sendUnsent() {
        for (f in ring) {
            if (f.sent) continue
            f.sent = true
            f.replay = false
            f.delivered = true
            for (c in chunker.add(f.pcm)) sendChunk(c)
        }
    }

    private fun sendChunk(c: ByteArray) {
        val l = link ?: return
        val limit = params.freeTpmLimit
        if (limit != null) {
            val tpm = usage.geminiInputTpm()
            if (!warned && tpm >= limit * params.warnRatio) {
                warned = true
                notify(LiveEvent.Notice("無料枠の上限（1分あたり${limit}トークン）に近づいています（いま約${tpm}）"))
            }
            // 十分に下がったら、また近づいたときに知らせられるようにする
            if (warned && tpm < limit * WARN_RESET_RATIO) warned = false
            if (tpm >= limit * params.pauseRatio) {
                if (!pausedForQuota) {
                    pausedForQuota = true
                    notify(LiveEvent.Notice("無料枠の上限を超えないよう、しばらく音を送るのを止めます"))
                }
                return
            }
            if (pausedForQuota) {
                pausedForQuota = false
                notify(LiveEvent.Notice("無料枠に余裕が戻ったので、音を送るのを再開しました"))
            }
        }
        l.sendAudio(c)
        usage.addInput(c.size, protocol.inputRate)
    }

    private fun notify(e: LiveEvent) {
        runCatching { scheduler.execute { listener(e) } }
    }

    /** 接続を作る。作るところで例外が出たら（キーに使えない文字があるなど）あきらめる。例外の文面は出さない（キーが入ることがある）。 */
    private fun openLinkSafely(): LiveLink? = try {
        openLink()
    } catch (e: Exception) {
        stopped = true
        state = State.IDLE
        notify(LiveEvent.Failed(FailKind.PROTOCOL, "接続を作れませんでした（キーに使えない文字が入っているかもしれません）"))
        null
    }

    private fun openLink(): LiveLink {
        var self: LiveLink? = null
        val l = factory.open { e -> onLinkEvent({ self }, e) }
        self = l
        sentSpeech = false
        // 新しい接続は、受け付けられるまで「まだ」として扱う（こちらから閉じた前の接続の受け付け時刻を引き継がない）
        readyAt = 0L
        return l
    }

    private fun onLinkEvent(who: () -> LiveLink?, e: LiveEvent) {
        // 接続を作っている最中に知らせが届いたときも、作り終えてから読む（feed は鍵を持ったまま接続を作る）
        val from = synchronized(lock) { who() }
        // 古い接続が訳の残りを出しているあいだは、新しい接続の訳を溜めておき、古い接続を閉じてから流す
        if (e is LiveEvent.Audio || e is LiveEvent.SourceText || e is LiveEvent.TranslatedText || e == LiveEvent.TurnComplete) {
            synchronized(outLock) {
                val hold = synchronized(lock) {
                    when {
                        from != null && retired.any { it === from } -> null
                        // 古い接続が訳の残りを出しているあいだは、古い接続以外の訳はすべて溜める（猶予のうちに開き直した接続も、止めたあとも）
                        from != null && from !== draining && (draining != null || replaying) -> { held += e; true }
                        else -> false
                    }
                }
                if (e is LiveEvent.Audio) usage.addOutput(e.pcm.size, e.sampleRate)
                // 打ち切った古い接続の訳か、溜めた訳でなければ、ここで流す（打ち切りと流しが前後しないよう、同じ鍵の中で）
                if (hold == false) listener(e)
            }
            return
        }
        when (e) {
            LiveEvent.Ready -> synchronized(lock) { if (from === link) readyAt = clock() }
            is LiveEvent.GoAway -> {
                // 前の切り替えが終わらないうちにまた切り替えるときは、前の古い接続を打ち切り、溜めた訳を先に流す
                val prev = synchronized(lock) { draining.takeIf { !stopped && from != null && from === link } }
                if (prev != null) endDraining(prev)
                var now: LiveLink? = null
                val switched = synchronized(lock) {
                    // 止めたあとや、もう切り替えた古い接続からの予告（残り時間の更新で何度も来る）では切り替えない
                    if (stopped || from !== link || from == null) return@synchronized false
                    // 新しい接続に移る。古いほうは、送った分の訳が届くのを少し待ってから閉じる
                    // しばらく安定していた接続が向こうの都合で終わるなら、それまでの失敗は数えない
                    if (readyAt != 0L && clock() - readyAt >= params.stableMs) failures = 0
                    // 古い接続に、区切りの途中の音と話し終わりを渡す（最後の言葉の訳を古い接続で出させる）
                    if (state == State.STREAMING && sentSpeech) {
                        chunker.drain()?.let { sendChunk(it) }
                        from.endOfSpeech()
                    }
                    // 受け付け済みの古い接続に渡した音は届いている。新しい接続が切れても送り直さない
                    if (readyAt != 0L) for (f in ring) f.delivered = false
                    val wasStreaming = state == State.STREAMING
                    link = if (wasStreaming) openLinkSafely() else null
                    // 新しい接続は、受け付けられるまで「まだ」として扱う
                    readyAt = 0L
                    // 古い接続に話し終わりを渡したので、新しい接続には次の話し声から送る（話し続けていればすぐ送り始める）
                    state = if (link != null && wasStreaming) State.HOLDING else State.IDLE
                    draining = from
                    // 待ってから打ち切る（予約できなければすぐ。鍵の外で行う）
                    if (runCatching { scheduler.schedule({ endDraining(from) }, OLD_LINK_GRACE_MS, TimeUnit.MILLISECONDS) }.isFailure) now = from
                    true
                }
                now?.let { endDraining(it) }
                if (switched) listener(LiveEvent.Notice("接続の切り替え（向こうの都合）"))
                return
            }
            LiveEvent.IdleClosed, LiveEvent.Closed -> {
                // いまの接続かどうかは鍵の中で読む。古い接続なら、鍵の外で溜めた訳を流す
                val current = synchronized(lock) {
                    if (from == null || from !== link) false else {
                        link = null; state = State.IDLE; chunker.reset()
                        // 繋がってしばらく安定していた接続がきれいに終わったなら、それまでの失敗は数えない
                        if (readyAt != 0L && clock() - readyAt >= params.stableMs) failures = 0
                        readyAt = 0L
                        true
                    }
                }
                if (!current && from != null) { releaseHeld(from); return }
                if (e == LiveEvent.Closed) return
            }
            is LiveEvent.Failed -> {
                // いまの接続かどうかは、状態を変えるのと同じ鍵の中で読む。古い接続の失敗は気にしない（溜めた訳は鍵の外で流す）
                var old = false
                val giveUp = synchronized(lock) {
                    if (from !== link) { old = true; return@synchronized false }
                    if (stopped) return
                    val wasStreaming = state == State.STREAMING
                    link = null
                    state = State.IDLE
                    replayRing()
                    val now = clock()
                    // 受け付けられる前に切れた接続に送った話し声は届いていない。それが溜めに残っていれば、
                    // 次に繋いだとき黙っていても送り直す（受け付け済みの接続の話し声は届いているので、黙っているなら送り直さない）
                    // 話している途中か、話し終わりをまだ知らせていないうちに切れたときも、溜めに残っている直近の話し声（最後の約1.5秒と話し終わりのあと）を送り直す
                    if ((readyAt == 0L || wasStreaming) && sentSpeech && ring.any { it.replay && it.speech }) spokeWhileWaiting = true
                    // 繋がってしばらく安定していたなら、それまでの失敗は数えない
                    if (readyAt != 0L && now - readyAt >= params.stableMs) failures = 0
                    readyAt = 0L
                    failures++
                    retryAt = now + minOf(8_000L, 1_000L shl (failures - 1).coerceAtMost(3))
                    e.kind.fatal || failures >= params.maxFailures
                }
                if (old) { if (from != null) releaseHeld(from); return }
                if (giveUp) {
                    synchronized(lock) { stopped = true }
                    listener(if (e.kind.fatal) e else LiveEvent.Failed(e.kind, "${params.maxFailures}回続けて繋がりませんでした（${e.message}）"))
                } else {
                    listener(LiveEvent.Notice("切れたので、次に話し始めたら繋ぎ直します（${e.message}）"))
                }
                return
            }
            else -> {}
        }
        listener(e)
    }

    /** 切り替えの猶予が過ぎたので、古い接続を打ち切り、溜めた訳を流す。 */
    private fun endDraining(old: LiveLink) {
        old.cancel()
        releaseHeld(old)
    }

    /** 古い接続が終わったので、溜めておいた新しい接続の訳を順に流す。状態の鍵（lock）を持たずに呼ぶ（listener は outLock だけ持って呼ぶ）。 */
    private fun releaseHeld(old: LiveLink) = synchronized(outLock) {
        synchronized(lock) {
            if (draining !== old) return
            draining = null
            retired.addLast(old)
            while (retired.size > MAX_RETIRED) retired.removeFirst()
            replaying = true
        }
        // 流しているあいだに新しい接続から届いた訳も held に溜まるので、空になるまで順に流す
        // listener が例外を投げても、溜めっぱなしにならないよう、流し終わりの印は必ず戻す
        try {
            while (true) {
                val out = synchronized(lock) {
                    if (held.isEmpty()) { replaying = false; null } else ArrayList(held).also { held.clear() }
                } ?: return
                for (e in out) listener(e)
            }
        } finally {
            synchronized(lock) { replaying = false }
        }
    }

    /** 届いたか分からない直近の音を、次の接続でもう一度送れるようにする。 */
    private fun replayRing() {
        // 実際に送った音だけを送り直す（送らないと決めた無音は、次の接続でも送らない）
        for (f in ring) if (f.delivered) { f.sent = false; f.replay = true; f.delivered = false }
        chunker.reset()
    }

    /** 止める。送った分の訳を受け取ってから閉じる。 */
    fun stop() {
        val (l, first) = synchronized(lock) {
            val first = !shuttingDown
            shuttingDown = true
            stopped = true
            state = State.IDLE
            (link.also { link = null }) to first
        }
        l?.close()
        // 古い接続を閉じる予約が残っていれば、それを済ませてから止める
        if (first) runCatching { scheduler.schedule({ scheduler.shutdown() }, OLD_LINK_GRACE_MS, TimeUnit.MILLISECONDS) }
    }

    companion object {
        const val OLD_LINK_GRACE_MS = 5_000L
        /** 遅れて届いた訳を流さない古い接続を、直近いくつまで覚えておくか。 */
        private const val MAX_RETIRED = 4
        /** 無料枠の上限に近づいた知らせを出したあと、上限のこの割合まで下がったら、また知らせられるようにする。 */
        const val WARN_RESET_RATIO = 0.5
        /**
         * 繋ぎ直しを待つあいだや、受け付けられる前の接続に話し声を送ったあとに溜めておく最長の音。
         * 繋ぎ直しは最長8秒待ち、受け付けられない接続の失敗が分かるまでは最長約20秒かかるので、それより長くする
         * （24kHz で約1.4MB）。
         */
        const val WAIT_RING_MS = 30_000
        /**
         * 溜めの上限。[WAIT_RING_MS] を超えたら話し声の前後に入らない無音から捨てるので、ここまで溜まるのは
         * ほとんど話し声のときだけ（24kHz で約2.9MB）。接続側が受け付け前に溜める量（[WebSocketLink]）もこれに合わせる。
         */
        const val MAX_RING_MS = 60_000
    }
}
