package io.github.goodlight999.eyewear.core.online

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PcmAndTextTest {
    @Test
    fun pcm16IsLittleEndianAndClamped() {
        val b = floatToPcm16(floatArrayOf(0f, 1f, -1f, 2f))
        assertEquals(listOf<Byte>(0, 0, 0xff.toByte(), 0x7f, 0x01, 0x80.toByte(), 0xff.toByte(), 0x7f), b.toList())
    }

    @Test
    fun upsamplerKeepsLengthAndShapeAcrossFrames() {
        val up = Upsampler16to24()
        val freq = 440.0
        val total = 16000
        val input = FloatArray(total) { sin(2 * PI * freq * it / 16000).toFloat() * 0.5f }
        val out = ArrayList<Float>()
        for (i in 0 until total step 512) out += up.process(input.copyOfRange(i, minOf(total, i + 512))).toList()
        // 1秒の 16kHz は 24kHz で 24000 点（端の数点の誤差は許す）
        assertTrue(abs(out.size - 24000) <= 2, "${out.size}")
        // 1サンプル（16kHz）遅れた同じ正弦波になっている
        var maxErr = 0.0
        for (k in 100 until out.size - 100) {
            val t = (k * 2.0 / 3.0 - 1.0) / 16000
            maxErr = maxOf(maxErr, abs(out[k] - sin(2 * PI * freq * t) * 0.5))
        }
        assertTrue(maxErr < 0.02, "誤差 $maxErr")
    }

    @Test
    fun chunkerSplitsIntoFixedSizes() {
        val c = Chunker(4)
        assertTrue(c.add(ByteArray(3)).isEmpty())
        val out = c.add(ByteArray(7)) // 合わせて10 → 4,4 と残り2
        assertEquals(listOf(4, 4), out.map { it.size })
        assertEquals(2, c.drain()?.size)
        assertNull(c.drain())
    }

    @Test
    fun joinerEmitsWholeSentences() {
        val j = TranscriptJoiner()
        assertTrue(j.add("こんに").isEmpty())
        assertEquals(listOf("こんにちは。"), j.add("ちは。元"))
        assertEquals(listOf("元気？", "「はい」"), j.add("気？「はい」").let { it + listOfNotNull(j.flush()) })
        // 半角の点は空白が続くまで待つ（小数点で切らない）
        assertTrue(j.add("It costs 3.").isEmpty())
        assertEquals(listOf("It costs 3.5 dollars."), j.add("5 dollars. Next").take(1))
        assertEquals("Next", j.flush())
        assertNull(j.flush())
    }

    @Test
    fun costEstimates() {
        // Gemini: 入力1分 $0.0053 + 出力1分 $0.0315
        assertEquals(0.0368, OnlineUsage.costUsd(OnlineProvider.GEMINI, 60.0, 60.0, true), 1e-9)
        assertEquals(0.034, OnlineUsage.costUsd(OnlineProvider.OPENAI, 60.0, 60.0, false), 1e-9)
        assertEquals(0.051, OnlineUsage.costUsd(OnlineProvider.OPENAI, 60.0, 0.0, true), 1e-9)
    }

    @Test
    fun usageCountsTheLastMinute() {
        var now = 0L
        val u = OnlineUsage { now }
        u.addInput(32000, 16000) // 1秒
        now = 30_000
        u.addInput(32000 * 10, 16000) // 10秒
        assertEquals(11.0, u.inputSecondsLastMinute(), 1e-9)
        assertEquals(275, u.geminiInputTpm())
        now = 70_000
        assertEquals(10.0, u.inputSecondsLastMinute(), 1e-9)
        assertEquals(11.0, u.inputSeconds, 1e-9)
    }
}
