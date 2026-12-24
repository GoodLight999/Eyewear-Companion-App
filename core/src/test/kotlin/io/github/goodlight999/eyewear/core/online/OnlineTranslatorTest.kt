package io.github.goodlight999.eyewear.core.online

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class OnlineTranslatorTest {
    private class FakeLink(val onEvent: (LiveEvent) -> Unit) : LiveLink {
        val audio = mutableListOf<ByteArray>()
        var ends = 0
        var closed = false
        override fun sendAudio(pcm: ByteArray) { audio += pcm }
        override fun endOfSpeech() { ends++ }
        override fun close() { closed = true }
        override fun cancel() { closed = true }
        val audioMs: Double get() = audio.sumOf { it.size } / 2.0 / 16
    }

    private class Rig(params: GateParams = GateParams(), protocol: LiveProtocol = GeminiLiveProtocol("k")) {
        var now = 0L
        val links = mutableListOf<FakeLink>()
        val events = mutableListOf<LiveEvent>()
        /** 訳を受け取ったあとに呼ばれる（受け取りの途中で別の接続から届く場合を試す）。 */
        var hook: (LiveEvent) -> Unit = {}
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        val t = OnlineTranslator(
            protocol,
            LinkFactory { cb -> FakeLink(cb).also { links += it } },
            { e -> synchronized(events) { events += e }; hook(e) },
            params,
            OnlineUsage { now },
            { now },
            scheduler,
        )
        /** 32ミリ秒のフレームを [ms] ぶん流す。 */
        fun run(ms: Int, speech: Boolean) {
            repeat(ms / 32) {
                t.feed(FloatArray(512), speech)
                now += 32
            }
        }
        fun settle() { scheduler.submit {}.get(2, TimeUnit.SECONDS) }
    }

    @Test
    fun silenceNeverConnects() {
        val r = Rig()
        r.run(10_000, speech = false)
        assertTrue(r.links.isEmpty())
    }

    @Test
    fun warmUpConnectsWithoutSendingAndClosesWhenNobodySpeaks() {
        val r = Rig()
        r.t.warmUp()
        assertEquals(1, r.links.size)
        r.links[0].onEvent(LiveEvent.Ready)
        r.run(30_000, speech = false)
        // 先に繋いだだけで、黙っているあいだは何も送らない
        assertEquals(0, r.links[0].audio.size)
        assertTrue(!r.links[0].closed)
        // 話し始めたら、同じ接続で送る（繋ぎ直さない）
        r.run(500, speech = true)
        assertEquals(1, r.links.size)
        assertTrue(r.links[0].audioMs >= 1_500, "${r.links[0].audioMs}")
    }

    @Test
    fun aWarmLinkNobodyUsesIsClosedAfterTheIdleTime() {
        val r = Rig()
        r.t.warmUp()
        r.links[0].onEvent(LiveEvent.Ready)
        r.run(61_000, speech = false)
        assertTrue(r.links[0].closed)
        assertEquals(0, r.links[0].audio.size)
        assertEquals(1, r.links.size)
    }

    @Test
    fun aWarmLinkThatFailsDoesNotReconnectWhileSilent() {
        val r = Rig()
        r.t.warmUp()
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.run(20_000, speech = false)
        assertEquals(1, r.links.size)
        r.run(500, speech = true)
        assertEquals(2, r.links.size)
    }

    @Test
    fun speechSendsPreRollThenTailThenStops() {
        val r = Rig()
        r.run(3_000, speech = false)
        r.run(1_000, speech = true)
        assertEquals(1, r.links.size)
        val l = r.links[0]
        // 話し始めの前の約1.5秒と、話し声の1秒が届いている（100ミリ秒ずつに区切るので端数は残る）
        assertTrue(l.audioMs in 2_300.0..2_600.0, "${l.audioMs}")
        r.run(960, speech = false)
        assertEquals(0, l.ends)
        r.run(200, speech = false)
        assertEquals(1, l.ends)
        val sent = l.audioMs
        // 話し終わりの1秒を送ったら止まる
        r.run(5_000, speech = false)
        assertEquals(sent, l.audioMs)
        assertTrue(!l.closed)
        // 次の話し声は同じ接続で、直前の1.5秒から送る
        r.run(320, speech = true)
        assertEquals(1, r.links.size)
        assertTrue(l.audioMs - sent in 1_700.0..1_900.0, "${l.audioMs - sent}")
    }

    @Test
    fun longSilenceClosesAndNextSpeechReconnects() {
        val r = Rig(GateParams(idleCloseMs = 10_000))
        r.run(500, speech = true)
        r.run(11_000, speech = false)
        assertTrue(r.links[0].closed)
        r.run(500, speech = true)
        assertEquals(2, r.links.size)
    }

    @Test
    fun goAwayMovesToANewLinkWhileTalking() {
        val r = Rig()
        r.run(500, speech = true)
        val old = r.links[0]
        old.onEvent(LiveEvent.GoAway(50.0))
        assertEquals(2, r.links.size)
        r.run(500, speech = true)
        assertTrue(r.links[1].audio.isNotEmpty())
        // 古い接続は少し待ってから閉じる（ここではまだ閉じていない）
        assertTrue(!old.closed)
    }

    @Test
    fun theNewLinksTranslationWaitsUntilTheOldLinkIsDone() {
        // 切り替えのあいだ、新しい接続の訳の声は古い接続が訳し終えるまで溜め、混ぜない
        val r = Rig()
        r.run(500, speech = true)
        val old = r.links[0]
        old.onEvent(LiveEvent.Ready)
        old.onEvent(LiveEvent.GoAway(50.0))
        val new = r.links[1]
        new.onEvent(LiveEvent.Audio(byteArrayOf(2), 24_000))
        old.onEvent(LiveEvent.Audio(byteArrayOf(1), 24_000))
        r.settle()
        assertEquals(listOf<Byte>(1), synchronized(r.events) { r.events.filterIsInstance<LiveEvent.Audio>().map { it.pcm[0] } })
        old.onEvent(LiveEvent.Closed)
        r.settle()
        assertEquals(listOf<Byte>(1, 2), synchronized(r.events) { r.events.filterIsInstance<LiveEvent.Audio>().map { it.pcm[0] } })
    }

    @Test
    fun aTranslationArrivingWhileTheHeldOnesPlayWaitsItsTurn() {
        // 溜めた訳を流している途中で新しい接続から届いた訳は、溜めた訳のあとに流す
        val r = Rig()
        r.run(500, speech = true)
        val old = r.links[0]
        old.onEvent(LiveEvent.Ready)
        old.onEvent(LiveEvent.GoAway(50.0))
        val new = r.links[1]
        new.onEvent(LiveEvent.Audio(byteArrayOf(2), 24_000))
        new.onEvent(LiveEvent.Audio(byteArrayOf(3), 24_000))
        old.onEvent(LiveEvent.Audio(byteArrayOf(1), 24_000))
        var sent = false
        r.hook = { e -> if (!sent && e is LiveEvent.Audio && e.pcm[0] == 2.toByte()) { sent = true; new.onEvent(LiveEvent.Audio(byteArrayOf(4), 24_000)) } }
        old.onEvent(LiveEvent.Closed)
        r.settle()
        assertEquals(listOf<Byte>(1, 2, 3, 4), synchronized(r.events) { r.events.filterIsInstance<LiveEvent.Audio>().map { it.pcm[0] } })
    }

    private fun Rig.audioOrder() = synchronized(events) { events.filterIsInstance<LiveEvent.Audio>().map { it.pcm[0] } }

    @Test
    fun heldTranslationsAreReleasedWithoutHoldingTheLock() {
        // 古い接続が失敗して溜めた訳を流すとき、鍵を持ったまま流さない（流している途中でも、ほかのスレッドが状態を読める）
        val r = Rig()
        r.run(500, speech = true)
        val old = r.links[0]
        old.onEvent(LiveEvent.Ready)
        old.onEvent(LiveEvent.GoAway(50.0))
        r.links[1].onEvent(LiveEvent.Audio(byteArrayOf(2), 24_000))
        var readable = false
        r.hook = { e ->
            if (e is LiveEvent.Audio && e.pcm[0] == 2.toByte()) {
                val th = thread { r.t.connected }
                th.join(1_000)
                readable = !th.isAlive
            }
        }
        old.onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.settle()
        assertEquals(listOf<Byte>(2), r.audioOrder())
        assertTrue(readable)
    }

    @Test
    fun afterStopTheNewLinksTranslationStillWaitsItsTurn() {
        // 止めたあとも、新しい接続の訳は古い接続の訳を追い越さない
        val r = Rig()
        r.run(500, speech = true)
        val old = r.links[0]
        old.onEvent(LiveEvent.Ready)
        old.onEvent(LiveEvent.GoAway(50.0))
        val new = r.links[1]
        new.onEvent(LiveEvent.Audio(byteArrayOf(2), 24_000))
        r.t.stop()
        new.onEvent(LiveEvent.Audio(byteArrayOf(3), 24_000))
        old.onEvent(LiveEvent.Audio(byteArrayOf(1), 24_000))
        assertEquals(listOf<Byte>(1), r.audioOrder())
        old.onEvent(LiveEvent.Closed)
        assertEquals(listOf<Byte>(1, 2, 3), r.audioOrder())
    }

    @Test
    fun aFinishedOldLinksLateTranslationIsDropped() {
        // 切り替えを終えた古い接続から遅れて届いた訳は、新しい接続の訳と混ぜない
        val r = Rig()
        r.run(500, speech = true)
        val old = r.links[0]
        old.onEvent(LiveEvent.Ready)
        old.onEvent(LiveEvent.GoAway(50.0))
        r.links[1].onEvent(LiveEvent.Audio(byteArrayOf(2), 24_000))
        old.onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        old.onEvent(LiveEvent.Audio(byteArrayOf(9), 24_000))
        r.links[1].onEvent(LiveEvent.Audio(byteArrayOf(3), 24_000))
        assertEquals(listOf<Byte>(2, 3), r.audioOrder())
    }

    @Test
    fun aSecondGoAwayEndsTheFirstOldLinkFirst() {
        // 切り替えの猶予のうちにまた切り替えるときは、前の古い接続を打ち切り、溜めた訳を先に流す
        val r = Rig()
        r.run(500, speech = true)
        val first = r.links[0]
        first.onEvent(LiveEvent.Ready)
        first.onEvent(LiveEvent.GoAway(50.0))
        r.run(500, speech = true)
        val second = r.links[1]
        second.onEvent(LiveEvent.Ready)
        second.onEvent(LiveEvent.Audio(byteArrayOf(2), 24_000))
        second.onEvent(LiveEvent.GoAway(50.0))
        assertTrue(first.closed)
        assertEquals(listOf<Byte>(2), r.audioOrder())
        assertEquals(3, r.links.size)
        // 2つめの切り替えでも、新しい接続の訳は古い接続が終わるまで待つ
        r.links[2].onEvent(LiveEvent.Audio(byteArrayOf(4), 24_000))
        second.onEvent(LiveEvent.Audio(byteArrayOf(3), 24_000))
        second.onEvent(LiveEvent.Closed)
        assertEquals(listOf<Byte>(2, 3, 4), r.audioOrder())
    }

    @Test
    fun aLinkOpenedLaterDuringTheGraceAlsoWaits() {
        // 話し終えたあとに切り替えの予告が来て、猶予のうちにまた話し始めたとき、そこで開いた接続の訳も古い接続のあとに流す
        val r = Rig()
        r.run(500, speech = true)
        val old = r.links[0]
        old.onEvent(LiveEvent.Ready)
        r.run(3_000, speech = false)
        old.onEvent(LiveEvent.GoAway(50.0))
        assertEquals(1, r.links.size)
        r.run(500, speech = true)
        assertEquals(2, r.links.size)
        r.links[1].onEvent(LiveEvent.Audio(byteArrayOf(2), 24_000))
        old.onEvent(LiveEvent.Audio(byteArrayOf(1), 24_000))
        assertEquals(listOf<Byte>(1), r.audioOrder())
        old.onEvent(LiveEvent.Closed)
        assertEquals(listOf<Byte>(1, 2), r.audioOrder())
    }

    @Test
    fun theOldLinksLastTranslationFinishesBeforeTheHeldOnesStart() {
        // 古い接続の訳を流している最中に古い接続が終わっても、溜めた新しい接続の訳はそのあとに流す
        val r = Rig()
        r.run(500, speech = true)
        val old = r.links[0]
        old.onEvent(LiveEvent.Ready)
        old.onEvent(LiveEvent.GoAway(50.0))
        r.links[1].onEvent(LiveEvent.Audio(byteArrayOf(2), 24_000))
        var overtaken = false
        r.hook = { e ->
            if (e is LiveEvent.Audio && e.pcm[0] == 1.toByte()) {
                thread { old.onEvent(LiveEvent.Failed(FailKind.NETWORK, "down")) }.join(300)
                overtaken = r.audioOrder().contains(2.toByte())
            }
        }
        old.onEvent(LiveEvent.Audio(byteArrayOf(1), 24_000))
        Thread.sleep(300)
        assertEquals(listOf<Byte>(1, 2), r.audioOrder())
        assertTrue(!overtaken)
    }

    @Test
    fun aLinkReopenedDuringTheGraceStillWaitsBehindTheOldLink() {
        // 猶予のうちに新しい接続が失敗して開き直しても、どちらの訳も古い接続のあとに流す
        val r = Rig()
        r.run(500, speech = true)
        val old = r.links[0]
        old.onEvent(LiveEvent.Ready)
        old.onEvent(LiveEvent.GoAway(50.0))
        val b = r.links[1]
        b.onEvent(LiveEvent.Audio(byteArrayOf(2), 24_000))
        b.onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.now += 2_000
        r.run(500, speech = true)
        val c = r.links.last()
        assertTrue(c !== b)
        b.onEvent(LiveEvent.Audio(byteArrayOf(3), 24_000))
        c.onEvent(LiveEvent.Audio(byteArrayOf(4), 24_000))
        old.onEvent(LiveEvent.Audio(byteArrayOf(1), 24_000))
        assertEquals(listOf<Byte>(1), r.audioOrder())
        old.onEvent(LiveEvent.Closed)
        assertEquals(listOf<Byte>(1, 2, 3, 4), r.audioOrder())
    }

    @Test
    fun anEarlierRetiredLinkStaysSilentAfterALaterOneRetires() {
        // 切り替えが続いても、前に打ち切った古い接続の遅れた訳は流さない
        val r = Rig()
        r.run(500, speech = true)
        val a = r.links[0]
        a.onEvent(LiveEvent.Ready)
        a.onEvent(LiveEvent.GoAway(50.0))
        r.run(500, speech = true)
        val b = r.links[1]
        b.onEvent(LiveEvent.Ready)
        b.onEvent(LiveEvent.GoAway(50.0))
        b.onEvent(LiveEvent.Closed)
        a.onEvent(LiveEvent.Audio(byteArrayOf(9), 24_000))
        b.onEvent(LiveEvent.Audio(byteArrayOf(8), 24_000))
        r.links[2].onEvent(LiveEvent.Audio(byteArrayOf(5), 24_000))
        assertEquals(listOf<Byte>(5), r.audioOrder())
    }

    @Test
    fun aRepeatedGoAwayFromTheOldLinkDoesNotAnnounceASwitch() {
        // もう切り替えた古い接続から残り時間の更新が来ても、切り替えの知らせは出さない
        val r = Rig()
        r.run(500, speech = true)
        val old = r.links[0]
        old.onEvent(LiveEvent.Ready)
        old.onEvent(LiveEvent.GoAway(50.0))
        old.onEvent(LiveEvent.GoAway(20.0))
        r.t.stop()
        r.links[1].onEvent(LiveEvent.GoAway(50.0))
        r.settle()
        assertEquals(1, synchronized(r.events) { r.events.count { it is LiveEvent.Notice && it.message.contains("切り替え") } })
        assertEquals(2, r.links.size)
    }

    @Test
    fun aFailingListenerDoesNotLeaveTranslationsHeldForever() {
        // 溜めた訳を流している最中に受け取り側が例外を投げても、そのあとの訳は溜めっぱなしにならない
        val r = Rig()
        r.run(500, speech = true)
        val old = r.links[0]
        old.onEvent(LiveEvent.Ready)
        old.onEvent(LiveEvent.GoAway(50.0))
        val new = r.links[1]
        new.onEvent(LiveEvent.Audio(byteArrayOf(2), 24_000))
        r.hook = { e -> if (e is LiveEvent.Audio && e.pcm[0] == 2.toByte()) error("boom") }
        runCatching { old.onEvent(LiveEvent.Closed) }
        r.hook = {}
        new.onEvent(LiveEvent.Audio(byteArrayOf(3), 24_000))
        assertEquals(listOf<Byte>(2, 3), r.audioOrder())
    }

    @Test
    fun afterAGoAwayTheNewLinkGetsNothingIfTheSpeakerStops() {
        val r = Rig()
        r.run(1_000, speech = true)
        r.links[0].onEvent(LiveEvent.Ready)
        r.links[0].onEvent(LiveEvent.GoAway(50.0))
        r.run(3_000, speech = false)
        assertEquals(2, r.links.size)
        assertTrue(r.links[1].audio.isEmpty())
        assertEquals(0, r.links[1].ends)
    }

    @Test
    fun networkFailuresRetryWithWaitsThenGiveUp() {
        val r = Rig()
        repeat(4) {
            r.run(300, speech = true)
            r.links.last().onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
            r.run(10_000, speech = false)
        }
        r.settle()
        assertEquals(0, r.events.count { it is LiveEvent.Failed })
        r.run(300, speech = true)
        r.links.last().onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.settle()
        assertIs<LiveEvent.Failed>(r.events.last())
        // あきらめたあとは繋がない
        val n = r.links.size
        r.run(1_000, speech = true)
        assertEquals(n, r.links.size)
    }

    @Test
    fun reconnectWaitsAfterAFailure() {
        val r = Rig()
        r.run(300, speech = true)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        // 1回目の失敗のあとは1秒待つ。そのあいだ話し続けても繋がない
        r.run(900, speech = true)
        assertEquals(1, r.links.size)
        r.run(200, speech = true)
        assertEquals(2, r.links.size)
        // 待っていた間の音も、直近の溜めから送り直す（ここでは話し始めからの約1.3秒）
        assertTrue(r.links[1].audioMs >= 1_200, "${r.links[1].audioMs}")
        r.links[1].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        // 2回目は2秒待つ
        r.run(1_900, speech = true)
        assertEquals(2, r.links.size)
        r.run(200, speech = true)
        assertEquals(3, r.links.size)
    }

    @Test
    fun speechDuringTheWaitIsSentAfterwards() {
        val r = Rig()
        r.run(300, speech = true)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down")) // 古い接続の二度目の知らせは数えない
        // 待つあいだに「はい」とだけ言って黙る
        r.run(320, speech = true)
        r.run(2_000, speech = false)
        // 待ち終えたら、黙っていても繋いで、待つあいだの話し声を送る
        assertEquals(2, r.links.size)
        assertTrue(r.links[1].audioMs >= 1_500, "${r.links[1].audioMs}")
    }

    @Test
    fun speechIsKeptWhenTheRetryAlsoFailsBeforeReady() {
        val r = Rig()
        r.run(300, speech = true)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.run(640, speech = true) // 待つあいだに話す
        r.run(1_000, speech = false)
        assertEquals(2, r.links.size)
        // 繋ぎ直した接続も受け付けられる前に切れ、そのあいだは黙っている
        r.links[1].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.run(2_500, speech = false)
        // 3本目にも、待つあいだの話し声が届く（直前の1.5秒の無音だけにならない）
        assertEquals(3, r.links.size)
        // 話し声（0.3秒＋0.64秒）と話し終わりのあとの1秒だけを送り、待つあいだの無音は送らない
        assertTrue(r.links[2].audioMs in 1_800.0..2_600.0, "${r.links[2].audioMs}")
    }

    @Test
    fun speechIsKeptWhenTheFirstHandshakeFailsLater() {
        // 最初の接続が受け付けられないまま数秒後に切れても、短い話し声は落とさず次の接続で送る
        val r = Rig()
        r.run(320, speech = true)
        r.run(5_000, speech = false)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.SERVER, "no setup reply"))
        r.run(3_000, speech = false)
        assertEquals(2, r.links.size)
        // 話し声と、その前後だけを送る（黙っていた5秒と3秒は送らない）
        assertTrue(r.links[1].audioMs in 1_200.0..2_400.0, "${r.links[1].audioMs}")
    }

    @Test
    fun aLongSilenceBeforeTheHandshakeFailsIsNotSentAgain() {
        val r = Rig()
        r.run(320, speech = true)
        r.run(9_000, speech = false)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.SERVER, "no setup reply"))
        r.run(3_000, speech = false)
        assertEquals(2, r.links.size)
        assertTrue(r.links[1].audioMs in 1_200.0..2_400.0, "${r.links[1].audioMs}")
    }

    @Test
    fun aShortWordWhileWaitingLongSendsOnlyThatWord() {
        val r = Rig()
        // 4回続けて失敗させ、次に繋ぐまで8秒待つ状態にする
        r.run(100, speech = true)
        for (wait in listOf(1_100, 2_100, 4_100)) {
            r.links.last().onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
            r.run(wait, speech = true)
        }
        val last = r.links.last()
        last.onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        assertEquals(4, r.links.size)
        // 待つあいだに0.3秒だけ話して黙る
        r.run(320, speech = true)
        r.run(9_000, speech = false)
        assertEquals(5, r.links.size)
        // 送り直す分と、0.3秒の話し声とその前後だけ（待つあいだの無音はまとめて送らない）
        assertTrue(r.links[4].audioMs <= last.audioMs + 320 + 1_000 + 200, "${last.audioMs} → ${r.links[4].audioMs}")
    }

    @Test
    fun silenceWeSkippedIsNotReplayedAfterTheNextFailure() {
        val r = Rig()
        r.run(100, speech = true)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.run(7_000, speech = false)
        // 長く黙ってから話し始め、繋ぎ直した接続も受け付けられる前に切れる
        r.run(1_000, speech = true)
        val second = r.links.last()
        second.onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.run(3_000, speech = false)
        val third = r.links.last()
        assertTrue(third !== second)
        assertTrue(third.audioMs <= second.audioMs + 1_100, "${second.audioMs} → ${third.audioMs}")
    }

    @Test
    fun speechIsKeptWhenAnUnreadyLinkFailsAfterALongSilence() {
        // 受け付けられない接続の失敗が分かるまで15秒かかっても、その前の話し声は送り直す
        val r = Rig()
        r.run(1_000, speech = true)
        r.run(15_000, speech = false)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "timeout"))
        r.run(2_000, speech = false)
        assertEquals(2, r.links.size)
        assertTrue(r.links[1].audioMs >= 1_000, "${r.links[1].audioMs}")
        assertTrue(r.links[1].audioMs <= 4_000, "${r.links[1].audioMs}")
    }

    @Test
    fun speechSurvivesTwoSlowHandshakeFailuresInARow() {
        // 受け付けられない接続の失敗が分かるまで19秒かかり、それが2回続いても、最初の話し声は3本目に届く
        val r = Rig()
        r.run(1_000, speech = true)
        r.run(19_000, speech = false)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "timeout"))
        r.run(1_100, speech = false)
        assertEquals(2, r.links.size)
        r.run(19_000, speech = false)
        r.links[1].onEvent(LiveEvent.Failed(FailKind.NETWORK, "timeout"))
        r.run(2_200, speech = false)
        assertEquals(3, r.links.size)
        assertTrue(r.links[2].audioMs in 1_000.0..2_600.0, "${r.links[2].audioMs}")
    }

    @Test
    fun replayFromAReadyLinkIsDroppedIfNobodySpeaksForAWhile() {
        // 受け付け済みの接続が話し声の途中で切れ、2分黙ってから短く話す。2分前の音はまとめて送らない
        val r = Rig()
        r.run(500, speech = true)
        r.links[0].onEvent(LiveEvent.Ready)
        r.run(1_000, speech = true)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.run(120_000, speech = false)
        // 話している途中で切れたので、黙っていてもすぐ繋いで送り直す（それは話し声とその前後だけ）
        assertEquals(2, r.links.size)
        assertTrue(r.links[1].audioMs in 1_500.0..2_600.0, "${r.links[1].audioMs}")
        r.run(320, speech = true)
        r.run(2_000, speech = false)
        assertEquals(3, r.links.size)
        assertTrue(r.links[2].audioMs <= 3_000, "${r.links[2].audioMs}")
    }

    @Test
    fun speechCutOffMidwayIsResentEvenIfTheSpeakerPauses() {
        val r = Rig()
        r.run(500, speech = true)
        r.links[0].onEvent(LiveEvent.Ready)
        r.run(1_000, speech = true)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.run(4_000, speech = false)
        assertEquals(2, r.links.size)
        assertTrue(r.links[1].audioMs >= 1_500, "${r.links[1].audioMs}")
        assertEquals(1, r.links[1].ends)
    }

    @Test
    fun replayFromAReadyLinkIsSentIfSpeechResumesRightAway() {
        val r = Rig()
        r.run(500, speech = true)
        r.links[0].onEvent(LiveEvent.Ready)
        r.run(1_000, speech = true)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.run(1_100, speech = false)
        r.run(320, speech = true)
        r.run(2_000, speech = false)
        assertEquals(2, r.links.size)
        assertTrue(r.links[1].audioMs >= 2_500, "${r.links[1].audioMs}")
    }

    @Test
    fun speechSurvivesThreeSlowHandshakeFailuresInARow() {
        val r = Rig()
        r.run(1_000, speech = true)
        r.run(19_000, speech = false)
        for (wait in listOf(1_100, 2_100)) {
            r.links.last().onEvent(LiveEvent.Failed(FailKind.NETWORK, "timeout"))
            r.run(wait, speech = false)
            r.run(19_000, speech = false)
        }
        r.links.last().onEvent(LiveEvent.Failed(FailKind.NETWORK, "timeout"))
        r.run(4_200, speech = false)
        assertEquals(4, r.links.size)
        assertTrue(r.links[3].audioMs in 1_000.0..2_600.0, "${r.links[3].audioMs}")
    }

    @Test
    fun aGoAwayDuringTheTailEndsSpeechOnTheOldLink() {
        val r = Rig()
        r.run(1_000, speech = true)
        r.links[0].onEvent(LiveEvent.Ready)
        r.run(320, speech = false)
        r.links[0].onEvent(LiveEvent.GoAway(5.0))
        r.settle()
        assertEquals(1, r.links[0].ends)
    }

    @Test
    fun aStableLinkEndingWithGoAwayResetsTheCount() {
        val r = Rig(GateParams(maxFailures = 2))
        r.run(300, speech = true)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.run(1_500, speech = false)
        r.run(300, speech = true)
        r.links[1].onEvent(LiveEvent.Ready)
        r.run(60_000, speech = true)
        r.links[1].onEvent(LiveEvent.GoAway(10.0))
        r.run(300, speech = true)
        r.links[2].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.settle()
        assertTrue(synchronized(r.events) { r.events.none { it is LiveEvent.Failed } })
    }

    @Test
    fun aNewLinkAfterALocalIdleCloseStartsAsNotReady() {
        // 黙って閉じた（受け付け済みだった）接続のあと、次の接続が受け付けられずに切れても、話し声を送り直す
        val r = Rig(GateParams(idleCloseMs = 10_000))
        r.run(500, speech = true)
        r.links[0].onEvent(LiveEvent.Ready)
        r.run(11_000, speech = false)
        assertTrue(r.links[0].closed)
        r.run(320, speech = true)
        r.run(2_000, speech = false)
        r.links[1].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.run(3_000, speech = false)
        assertEquals(3, r.links.size)
        assertTrue(r.links[2].audioMs >= 1_500, "${r.links[2].audioMs}")
    }

    @Test
    fun aStableConnectionWeCloseForSilenceAlsoResetsTheCount() {
        // 一度の失敗のあと、安定した接続をこちらから黙って閉じたら、失敗の数え直しになる（離れた失敗が5回続きに数えられない）
        val r = Rig(GateParams(idleCloseMs = 15_000, maxFailures = 2))
        repeat(3) {
            r.run(500, speech = true)
            val l = r.links.last()
            l.onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
            r.run(9_000, speech = false)
            r.run(500, speech = true)
            r.links.last().onEvent(LiveEvent.Ready)
            r.run(16_000, speech = false)
            assertTrue(r.links.last().closed)
        }
        r.settle()
        assertEquals(0, r.events.count { it is LiveEvent.Failed })
    }

    @Test
    fun aDropWhileSilentDoesNotReconnectOnItsOwn() {
        // 受け付け済みの接続が、話し終わって黙っているあいだに切れても、黙っているうちは繋ぎ直さない（無音を送らない）
        val r = Rig()
        r.run(500, speech = true)
        r.links[0].onEvent(LiveEvent.Ready)
        r.run(3_000, speech = false)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.NETWORK, "down"))
        r.run(20_000, speech = false)
        assertEquals(1, r.links.size)
        r.settle()
        assertEquals(0, r.events.count { it is LiveEvent.Failed })
    }

    @Test
    fun aStableConnectionThatClosesCleanlyResetsTheCount() {
        val r = Rig()
        repeat(8) {
            r.run(300, speech = true)
            r.links.last().onEvent(LiveEvent.Failed(FailKind.SERVER, "blip"))
            r.run(10_000, speech = false)
            r.run(300, speech = true)
            r.links.last().onEvent(LiveEvent.Ready)
            r.run(11_000, speech = true)
            // 本番で「安定した接続がきれいに終わる」のは、向こうの無通信切断（IdleClosed）
            r.links.last().onEvent(LiveEvent.IdleClosed)
            r.run(1_000, speech = false)
        }
        r.settle()
        assertEquals(0, r.events.count { it is LiveEvent.Failed })
    }

    @Test
    fun aStableConnectionResetsTheFailureCount() {
        val r = Rig()
        repeat(8) {
            r.run(300, speech = true)
            r.links.last().onEvent(LiveEvent.Ready)
            r.run(10_500, speech = true)
            r.links.last().onEvent(LiveEvent.Failed(FailKind.SERVER, "blip"))
            r.run(10_000, speech = false)
        }
        r.settle()
        assertEquals(0, r.events.count { it is LiveEvent.Failed })
    }

    @Test
    fun quickDropsAfterReadyStillCount() {
        // 繋がってすぐ切られるのを繰り返しても、いつまでも繋ぎ直さない
        val r = Rig()
        repeat(5) {
            r.run(300, speech = true)
            r.links.last().onEvent(LiveEvent.Ready)
            r.links.last().onEvent(LiveEvent.Failed(FailKind.SERVER, "blip"))
            r.run(10_000, speech = false)
        }
        r.settle()
        assertEquals(1, r.events.count { it is LiveEvent.Failed })
    }

    @Test
    fun aLinkThatCannotBeCreatedStopsWithoutLeakingTheMessage() {
        val events = mutableListOf<LiveEvent>()
        val sched = Executors.newSingleThreadScheduledExecutor()
        var now = 0L
        val t = OnlineTranslator(
            GeminiLiveProtocol("k"),
            LinkFactory { throw IllegalArgumentException("Unexpected char 0x200b in x-goog-api-key value: SECRET") },
            { e -> synchronized(events) { events += e } },
            clock = { now },
            scheduler = sched,
        )
        repeat(10) { t.feed(FloatArray(512), true); now += 32 }
        sched.submit {}.get(2, TimeUnit.SECONDS)
        val f = assertIs<LiveEvent.Failed>(events.single())
        assertEquals(FailKind.PROTOCOL, f.kind)
        assertTrue("SECRET" !in f.message)
    }

    @Test
    fun wrongKeyStopsAtOnce() {
        val r = Rig()
        r.run(300, speech = true)
        r.links[0].onEvent(LiveEvent.Failed(FailKind.AUTH, "API key not valid"))
        assertEquals(FailKind.AUTH, assertIs<LiveEvent.Failed>(r.events.last()).kind)
    }

    @Test
    fun freeTierPausesNearTheLimit() {
        // 上限を小さくして試す: 1分あたり 500 トークン ＝ 20秒ぶんの音
        val r = Rig(GateParams(freeTpmLimit = 500))
        r.run(30_000, speech = true)
        r.settle()
        val notices = r.events.filterIsInstance<LiveEvent.Notice>().map { it.message }
        assertTrue(notices.any { "近づいています" in it }, "$notices")
        assertTrue(notices.any { "止めます" in it }, "$notices")
        // 送ったのは上限の95%（19秒）ほどまで
        assertTrue(r.links[0].audioMs < 19_500, "${r.links[0].audioMs}")
    }

    @Test
    fun openAiGets24kHzIn200msChunks() {
        val r = Rig(protocol = OpenAiTranslateProtocol("k"))
        r.run(1_000, speech = true)
        val l = r.links[0]
        assertTrue(l.audio.all { it.size == 24_000 * 2 / 5 })
        assertTrue(l.audio.isNotEmpty())
    }
}
