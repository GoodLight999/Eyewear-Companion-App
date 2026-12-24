package io.github.goodlight999.eyewear.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TtsPacerTest {
    /** 端末の読み上げの代わり。渡された文を順に、見積もりどおりの時間で読む。 */
    private class Engine {
        val sent = ArrayList<Triple<TtsPacer.Item, Float, Boolean>>()
        var fail: (TtsPacer.Item) -> Boolean = { false }
        var now = 0L
        lateinit var pacer: TtsPacer
        private var next = 0
        val idleCalls get() = idle
        var idle = 0

        fun make(): TtsPacer = TtsPacer({ item, rate, flush ->
            if (fail(item)) false else { sent += Triple(item, rate, flush); true }
        }).also { p -> pacer = p; p.onIdle = { idle++ } }

        /** 次の文を最後まで読む。読む文がなければ false。 */
        fun playOne(): Boolean {
            if (next >= sent.size) return false
            val (item, rate) = sent[next++]
            pacer.onStart(item.id, now)
            now += (item.estSec * 1000 / rate).toLong()
            pacer.onDone(item.id, now)
            return true
        }

        fun ratesOf(lang: String = "ja") = sent.filter { it.first.lang == lang }.map { it.second }
    }

    private val s3 = "あ".repeat(13) + "。" // 等倍でおよそ3秒

    @Test
    fun aLoneTranslationIsReadAtTheUsualSpeed() {
        val e = Engine(); val p = e.make()
        p.add(listOf(s3, s3, s3, s3), "ja", 1.2f, 2.0f, e.now)
        while (e.playOne()) Unit
        assertEquals(listOf(1.2f, 1.2f, 1.2f, 1.2f), e.ratesOf())
        assertEquals(1, e.idle)
        assertFalse(p.busy)
    }

    @Test
    fun aTranslationThatQueuesBehindAnotherSwitchesStraightToTheMaximumAndBack() {
        val e = Engine(); val p = e.make()
        p.add(listOf(s3, s3, s3), "ja", 1.0f, 2.0f, e.now)
        e.playOne()
        // 1つ目の訳の2文目を読み始めたところで、次の訳が届く（前の訳が約6秒残っている）
        p.add(listOf(s3, s3, s3, s3, s3, s3), "ja", 1.0f, 2.0f, e.now)
        while (e.playOne()) Unit
        val r = e.ratesOf()
        assertEquals(listOf(1.0f, 1.0f, 1.0f), r.take(3))
        // 遅れた訳は最大の速さで読み、追いついたら、ふだんの速さに一気に戻す（途中の速さはない）
        assertEquals(2.0f, r[3])
        assertTrue(r.all { it == 1.0f || it == 2.0f }, "$r")
        assertEquals(1.0f, r.last(), "$r")
        // 静かになったあとに届いた訳は、ふだんの速さから読む
        val before = e.sent.size
        e.now += 5000
        p.add(listOf(s3), "ja", 1.0f, 2.0f, e.now)
        assertEquals(1.0f, e.sent[before].second)
    }

    @Test
    fun withTheMaximumAtOrBelowTheUsualSpeedItNeverSpeedsUp() {
        val e = Engine(); val p = e.make()
        p.add(List(5) { s3 }, "ja", 1.2f, 1.0f, e.now)
        p.add(List(5) { s3 }, "ja", 1.2f, 1.0f, e.now)
        while (e.playOne()) Unit
        assertTrue(e.ratesOf().all { it == 1.2f })
    }

    @Test
    fun onlyTheSentenceBeingReadAndTheNextOneAreHandedOver() {
        val e = Engine(); val p = e.make()
        p.add(List(6) { s3 }, "ja", 1.0f, 2.0f, e.now)
        assertEquals(TtsPacer.AHEAD, e.sent.size)
        e.playOne()
        assertEquals(TtsPacer.AHEAD + 1, e.sent.size)
    }

    @Test
    fun flushDropsWhatWasWaitingAndIgnoresTheOldSentences() {
        val e = Engine(); val p = e.make()
        p.add(List(5) { s3 }, "ja", 1.0f, 2.0f, e.now)
        val old = e.sent.map { it.first.id }
        p.add(listOf("はい。"), "ja", 1.0f, 1.0f, e.now, flush = true)
        val last = e.sent.last()
        assertEquals("はい。", last.first.text)
        assertTrue(last.third, "最初の文は読み上げ側の順番待ちも捨てて読む")
        // 捨てた文の「止められた」知らせは数えない
        old.forEach { p.onDone(it, e.now, completed = false) }
        assertEquals(0, e.idle)
        p.onStart(last.first.id, e.now); p.onDone(last.first.id, e.now + 500)
        assertEquals(1, e.idle)
        assertEquals(old.size + 1, e.sent.size)
    }

    @Test
    fun aSentenceTheEngineRefusesIsSkipped() {
        val e = Engine(); val p = e.make()
        e.fail = { it.text.startsWith("い") }
        p.add(listOf("いいえ。", s3), "ja", 1.0f, 2.0f, e.now)
        assertEquals(listOf(s3), e.sent.map { it.first.text })
        while (e.playOne()) Unit
        assertFalse(p.busy)
    }

    @Test
    fun theEstimateLearnsFromHowLongReadingActuallyTook() {
        val d = SpeechDuration()
        val raw = d.estimateSec(s3, "ja")
        d.learn(s3, "ja", (raw * 2 * 1000).toLong(), 1.0f)
        assertEquals(raw * 2, d.estimateSec(s3, "ja"), 0.01)
        // 速く読んだ時間は、等倍に直して覚える
        val d2 = SpeechDuration()
        d2.learn(s3, "ja", (raw * 1000 / 2).toLong(), 2.0f)
        assertEquals(raw, d2.estimateSec(s3, "ja"), 0.01)
        // ほかの言語には効かない
        assertEquals(SpeechDuration.rawSec("hello world"), d.estimateSec("hello world", "en"), 1e-9)
    }

    @Test
    fun aStoppedSentenceDoesNotTeachTheEstimate() {
        val e = Engine(); val p = e.make()
        p.add(listOf(s3, s3), "ja", 1.0f, 2.0f, e.now)
        val first = e.sent[0].first
        p.onStart(first.id, 0)
        p.onDone(first.id, 100, completed = false)
        // 見積もりはそのまま（短く止められた時間を覚えていない）
        p.add(listOf(s3), "ja", 1.0f, 2.0f, 100)
        assertEquals(first.estSec, e.sent.last().first.estSec, 1e-9)
    }

    @Test
    fun theRoughEstimateCountsLettersByScript() {
        assertEquals(16 / 4.4, SpeechDuration.rawSec("今日は、晴れのち曇りになるでしょう。"), 1e-9)
        assertEquals(10 / 13.0, SpeechDuration.rawSec("Hello, world!"), 1e-9)
        assertEquals(0.0, SpeechDuration.rawSec("、。！ ?"), 1e-9)
    }

    @Test
    fun sentencesAreSplitOneByOneButNotInsideNumbers() {
        assertEquals(listOf("今日は晴れ。", "明日は雨です！", "Pi is 3.14.", "Done"),
            SpeechText.sentences("今日は晴れ。明日は雨です！Pi is 3.14. Done"))
        assertEquals(3, SpeechText.sentences("あ".repeat(700), 300).size)
    }

    // ---- Gemini の7周目（6ba6680 のレビュー）の指摘 ----

    @Test
    fun aLoneTranslationReadSlowerThanNormalDoesNotSpeedUp() {
        val e = Engine(); val p = e.make()
        val s25 = "あ".repeat(11) + "。" // 等倍でおよそ2.5秒
        p.add(listOf(s25, s25, s25, s25, s25), "ja", 0.7f, 2.0f, e.now)
        while (e.playOne()) Unit
        assertTrue(e.ratesOf().all { it == 0.7f }, "${e.ratesOf()}")
    }

    @Test
    fun aTranslationQueuedBehindALongOneStartsCatchingUpAtOnce() {
        val e = Engine(); val p = e.make()
        val s2 = "あ".repeat(9) + "。" // 等倍でおよそ2秒
        p.add(List(5) { s2 }, "ja", 1.2f, 2.0f, e.now)
        e.now += 500
        // 0.5秒後に次の訳（約10秒）が届く。1つ目の訳の残りの文から、もう最大の速さにする
        p.add(List(5) { s2 }, "ja", 1.2f, 2.0f, e.now)
        while (e.playOne()) Unit
        val r = e.ratesOf()
        assertEquals(1.2f, r[0])
        assertEquals(2.0f, r[2], "$r")
    }

    @Test
    fun flushCarriesOverWhenTheFirstSentenceIsRefused() {
        val e = Engine(); val p = e.make()
        p.add(List(3) { s3 }, "ja", 1.0f, 2.0f, e.now)
        e.fail = { it.text == "だめ。" }
        p.add(listOf("だめ。", "はい。"), "ja", 1.0f, 1.0f, e.now, flush = true)
        val last = e.sent.last()
        assertEquals("はい。", last.first.text)
        assertTrue(last.third, "断られた文のぶんの「捨てて読む」を次の文が引き継ぐ")
    }

    @Test
    fun sentencesKeepClosingMarksAbbreviationsAndWords() {
        assertEquals(listOf("「ありがとう。」", "次へ"), SpeechText.sentences("「ありがとう。」次へ"))
        assertEquals(listOf("本当に！？", "次へ"), SpeechText.sentences("本当に！？次へ"))
        assertEquals(listOf("\"Hello.\"", "Next"), SpeechText.sentences("\"Hello.\" Next"))
        assertEquals(listOf("Mr. Smith met Dr. Tanaka, e.g. at noon.", "1. First"),
            SpeechText.sentences("Mr. Smith met Dr. Tanaka, e.g. at noon. 1. First"))
        assertEquals(listOf("Wait...", "Go"), SpeechText.sentences("Wait... Go"))
        // 長すぎる文は単語の途中で切らない
        val long = "word ".repeat(80).trim()
        val parts = SpeechText.sentences(long, 100)
        assertTrue(parts.all { p -> p.split(" ").all { it == "word" } }, "$parts")
        assertEquals(long.replace(" ", ""), parts.joinToString("").replace(" ", ""))
    }

    // ---- Gemini の8周目（9ecab6b のレビュー）の指摘 ----

    @Test
    fun aNewLineEndsTheSentenceWithoutTakingTheNextLinesQuote() {
        assertEquals(listOf("彼は言った", "\"Hello.\""), SpeechText.sentences("彼は言った\n\"Hello.\""))
        assertEquals(listOf("ありがとう。", "\"Hello.\""), SpeechText.sentences("ありがとう。\n\"Hello.\""))
        // 空白を挟まない開きの引用符も、前の文に入れない
        assertEquals(listOf("彼は言った。", "\"Hello.\""), SpeechText.sentences("彼は言った。\"Hello.\""))
        // 閉じの引用符は前の文に入れる
        assertEquals(listOf("He said \"Stop.\"", "Then left."), SpeechText.sentences("He said \"Stop.\" Then left."))
    }

    @Test
    fun anEnglishSentenceEndingInANumberIsStillSplit() {
        assertEquals(listOf("The meeting is at 3.", "Please be on time."),
            SpeechText.sentences("The meeting is at 3. Please be on time."))
        assertEquals(listOf("It is 2026.", "Happy New Year."), SpeechText.sentences("It is 2026. Happy New Year."))
        // 文の頭の番号では切らない
        assertEquals(listOf("1. First item.", "2. Second item."), SpeechText.sentences("1. First item. 2. Second item."))
    }
}
