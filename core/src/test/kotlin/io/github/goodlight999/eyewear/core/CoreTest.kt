package io.github.goodlight999.eyewear.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlamoPromptTest {
    @Test
    fun simple() {
        assertEquals(
            "<|plamo:tag|>dataset<|plamo:msg|>translation<|plamo:tag|>input<|plamo:msg|>会議は来週の月曜日に変更されました。<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>en<|plamo:msg|>",
            PlamoPrompt.build("会議は来週の月曜日に変更されました。", "en"),
        )
    }

    @Test
    fun allOptionsMatchesModelCard() {
        val p = PlamoPrompt.build(
            text = "オーナーでフィルタリングすることもできます。",
            targetLang = "en",
            sourceLang = "ja",
            history = listOf(
                PlamoPrompt.Turn("プロジェクトの管理画面を開きます。", "Open the project dashboard."),
                PlamoPrompt.Turn("進行中のタスクがすべて表示されます。", "It lists all active tasks."),
            ),
            glossary = listOf(PlamoPrompt.GlossaryEntry("オーナー", "assignee")),
            context = "プロジェクト管理ツールのヘルプページです。",
        )
        val expected = "<|plamo:tag|>dataset<|plamo:msg|>translation" +
            "<|plamo:tag|>context<|plamo:msg|>プロジェクト管理ツールのヘルプページです。" +
            "<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>ja<|plamo:msg|>プロジェクトの管理画面を開きます。" +
            "<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>en<|plamo:msg|>Open the project dashboard." +
            "<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>ja<|plamo:msg|>進行中のタスクがすべて表示されます。" +
            "<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>en<|plamo:msg|>It lists all active tasks." +
            "<|plamo:tag|>glossary<|plamo:index|>オーナー<|plamo:item|>assignee" +
            "<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>ja<|plamo:msg|>オーナーでフィルタリングすることもできます。" +
            "<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>en<|plamo:msg|>"
        assertEquals(expected, p)
    }

    @Test
    fun formOnlyForJapanese() {
        assertTrue(PlamoPrompt.build("This is convenient.", "ja", form = PlamoPrompt.Form.POLITE)
            .endsWith("<|plamo:val|>ja<|plamo:key|>form<|plamo:val|>polite<|plamo:msg|>"))
        assertFalse(PlamoPrompt.build("便利です", "en", form = PlamoPrompt.Form.POLITE).contains("form"))
    }

    @Test
    fun trimOutput() {
        assertEquals("Hello.", PlamoPrompt.trimOutput("Hello.<|plamo:tag|>input"))
        assertEquals("Hello.", PlamoPrompt.trimOutput("Hello.<|plamo:bos|>"))
        assertEquals("Hello.", PlamoPrompt.trimOutput("Hello.<|plam"))
        assertEquals("a <| b |> c", PlamoPrompt.trimOutput("a <| b |> c"))
    }
}

class AgentRouterTest {
    @Test
    fun routesByName() {
        val r = AgentRouter()
        assertEquals(RoutedCommand(AgentTarget.GEMINI, "明日の天気は？", true), r.route("ジェミニ、明日の天気は？"))
        assertEquals(RoutedCommand(AgentTarget.GEMINI, "傘はいる？", false), r.route("傘はいる？"))
        assertEquals(AgentTarget.CHATGPT, r.route("ChatGPT, summarize this").target)
        assertEquals("summarize this", r.route("Chat GPT, summarize this").body)
        assertEquals(AgentTarget.CHATGPT, r.route("ＣｈａｔＧＰＴ、要約して").target)
        assertEquals("要約して", r.route("ＣｈａｔＧＰＴ、要約して").body)
        assertEquals(RoutedCommand(AgentTarget.MUSE, "今日の予定を教えて", true), r.route("ねえミューズ、今日の予定を教えて"))
        assertEquals(RoutedCommand(AgentTarget.CLAUDE, "これを直して", true), r.route("クロードさん、これを直して"))
    }

    @Test
    fun defaultWhenNoName() {
        val r = AgentRouter(AgentTarget.MUSE)
        assertEquals(AgentTarget.MUSE, r.route("おはよう").target)
    }
}

class SpeechTextTest {
    @Test
    fun stripsMarkdown() {
        val s = SpeechText.forSpeech("# 見出し\n- **大事**な点\n- [リンク先](https://example.com)\n```\ncode\n```")
        assertEquals("見出し\n大事な点\nリンク先\n（コードは画面に表示します）", s)
    }

    @Test
    fun chunks() {
        val c = SpeechText.chunks("あ".repeat(700), 300)
        assertEquals(3, c.size)
        assertEquals(700, c.sumOf { it.length })
    }
}

class EnergyGateTest {
    @Test
    fun opensOnLoudAndHangs() {
        val g = EnergyGate(hangMs = 96)
        val quiet = FloatArray(512) { 0.001f }
        val loud = FloatArray(512) { if (it % 2 == 0) 0.2f else -0.2f }
        repeat(20) { assertFalse(g.accept(quiet)) }
        assertTrue(g.accept(loud))
        assertTrue(g.accept(quiet)) // hang
        assertTrue(g.accept(quiet))
        assertFalse(g.accept(quiet))
    }
}

class ExtraNamesTest {
    @Test
    fun userAddedNameRoutesToItsAgent() {
        val r = AgentRouter()
        r.extraNames = mapOf(AgentTarget.MUSE to AgentRouter.parseNames("ルナ、ＬＵＮＡ"))
        assertEquals(RoutedCommand(AgentTarget.MUSE, "今日の予定", true), r.route("ねえルナ、今日の予定"))
        assertEquals(RoutedCommand(AgentTarget.MUSE, "hi", true), r.route("luna, hi"))
    }

    @Test
    fun parseIgnoresBlanks() {
        assertEquals(listOf("a", "b"), AgentRouter.parseNames(" a、, ,b\n"))
    }
}

class SpeechOnsetTest {
    private fun frame(v: Float) = FloatArray(512) { v }

    @Test
    fun keepsOnlyTheLastPartWhileTheGateIsClosed() {
        val o = SpeechOnset(preRollSec = 0.1f) // 1600サンプル = 4フレームあれば足りる
        repeat(10) { o.holdWhileClosed(frame(it.toFloat())) }
        val held = o.takeHeld()
        assertEquals(listOf(6f, 7f, 8f, 9f), held.map { it[0] })
        assertTrue(o.takeHeld().isEmpty())
    }

    @Test
    fun padsTheFrontOfASegmentFromWhatWasFed() {
        val o = SpeechOnset(padSec = 0.064f) // 1024サンプル = 2フレーム
        repeat(6) { o.recordFed(frame(it.toFloat())) }
        // VAD が 4フレーム目（通し番号 2048）から切り出した
        val seg = FloatArray(1024) { 9f }
        val out = o.padFront(2048, seg)
        assertEquals(2048, out.size)
        assertEquals(2f, out[0])
        assertEquals(3f, out[1023])
        assertEquals(9f, out[1024])
    }

    @Test
    fun doesNotRepeatTheEndOfThePreviousSegment() {
        val o = SpeechOnset(padSec = 0.064f)
        repeat(8) { o.recordFed(frame(it.toFloat())) }
        o.padFront(512, FloatArray(1024) { 1f }) // 512〜1536 を使った
        val out = o.padFront(2048, FloatArray(512) { 4f })
        // 2048 の 1024 前は 1024 だが、前の区間の終わり 1536 までしか戻らない
        assertEquals(1024, out.size)
        assertEquals(3f, out[0])
    }

    @Test
    fun keepsTheFrontOfALongUtteranceUntilItEnds() {
        val o = SpeechOnset(padSec = 0.064f)
        repeat(6) { o.recordFed(frame(it.toFloat())) }
        o.markSpeechStart() // 話し始めを VAD が見つけた（区間は 2048 から）
        // 10秒話し続けると、覚えている音は入れ替わってしまう
        repeat(312) { o.recordFed(frame(9f)) }
        val out = o.padFront(2048, FloatArray(512) { 9f })
        assertEquals(1536, out.size)
        assertEquals(2f, out[0])
        assertEquals(3f, out[1023])
    }

    @Test
    fun cannotPadBeforeTheFirstSample() {
        val o = SpeechOnset(padSec = 0.3f)
        o.recordFed(frame(1f))
        val seg = FloatArray(256) { 5f }
        val out = o.padFront(256, seg)
        assertEquals(512, out.size)
        assertEquals(1f, out[0])
    }
}
