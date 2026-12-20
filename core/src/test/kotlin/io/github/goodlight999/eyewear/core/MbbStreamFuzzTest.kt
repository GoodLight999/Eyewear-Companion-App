package io.github.goodlight999.eyewear.core

import kotlin.random.Random
import kotlin.test.*

/** 受信の切り分けに、壊れた入力・途中で切れた入力・長すぎる入力を大量に流す。 */
class MbbStreamFuzzTest {
    private fun battery(i: Int) = MbbPacket(0x01, 0x08, listOf(
        MbbTlv(1, byteArrayOf((i % 100).toByte())), MbbTlv(2, byteArrayOf(50, 60, 70)),
    )).encode()

    private fun feedInChunks(s: MbbStream, data: ByteArray, r: Random, maxChunk: Int): List<MbbPacket> {
        val got = ArrayList<MbbPacket>()
        var i = 0
        while (i < data.size) {
            val n = minOf(1 + r.nextInt(maxChunk), data.size - i)
            got += s.feed(data.copyOfRange(i, i + n))
            i += n
        }
        return got
    }

    @Test fun randomBytesNeverThrowAndNeverInventFrames() {
        val r = Random(1)
        repeat(50) {
            val s = MbbStream()
            val data = ByteArray(8000) { (if (r.nextInt(4) == 0) 0x5A else r.nextInt(256)).toByte() }
            val got = feedInChunks(s, data, r, 1024)
            // 乱数から CRC まで合う枠が出る確率は無視できるほど小さい
            assertTrue(got.size <= 1, "乱数から枠が ${got.size} 個出た")
        }
    }

    @Test fun everyFrameSurvivesGarbageBetweenThem() {
        val r = Random(2)
        repeat(1000) {
            val bytes = ArrayList<Byte>()
            val k = 1 + r.nextInt(5)
            repeat(k) { idx ->
                repeat(r.nextInt(20)) { bytes += (if (r.nextInt(3) == 0) 0x5A else r.nextInt(256)).toByte() }
                battery(idx).forEach { bytes += it }
            }
            val s = MbbStream()
            val got = ArrayList(feedInChunks(s, bytes.toByteArray(), r, 64))
            // 返事を待ちきったときの見直し（GlassesLink の問い合わせが時間切れのたびに呼ぶ）
            var guard = 0
            while (s.pending && guard++ < 200) got += s.resync()
            assertEquals(k, got.count { it.op == Mbb.BATTERY })
        }
    }

    @Test fun strayHeaderDoesNotHoldBackTheNextFrame() {
        val s = MbbStream()
        // 4バイト目が 00 でない先頭は、その場で捨てる
        assertEquals(1, s.feed(byteArrayOf(0x5A, 0x0F, 0xFF.toByte()) + battery(1)).size)
        assertEquals(1, s.feed(byteArrayOf(0x5A, 0x00, 0x30) + battery(2)).size)
        // 見分けられない先頭（5A 長さ 00）は、返事を待ちきったときの見直しで捨てる
        assertTrue(s.feed(byteArrayOf(0x5A, 0x00, 0x30, 0x00) + battery(3)).isEmpty())
        assertEquals(1, s.resync().size)
        assertFalse(s.pending)
    }

    @Test fun frameCarryingAnotherFrameInsideIsNotSplitByReadBoundaries() {
        // TLV の値に、それだけで完全な枠になるバイト列が入っている返事
        val inner = battery(7)
        val outer = MbbPacket(0x01, 0x07, listOf(MbbTlv(7, inner), MbbTlv(10, "HUAWEI Eyewear 000139".encodeToByteArray()))).encode()
        val cut = 6 + 2 + inner.size
        for (at in listOf(cut, cut - 1, cut + 1, 8, outer.size - 1)) {
            val s = MbbStream()
            val got = s.feed(outer.copyOf(at)) + s.feed(outer.copyOfRange(at, outer.size))
            assertEquals(listOf(Mbb.VERSION), got.map { it.op }, "区切り $at")
        }
    }

    @Test fun framesSplitAtEveryByteBoundary() {
        val v = battery(3)
        for (cut in 1 until v.size) {
            val s = MbbStream()
            assertTrue(s.feed(v.copyOf(cut)).isEmpty())
            assertEquals(1, s.feed(v.copyOfRange(cut, v.size)).size)
        }
    }

    @Test fun oversizedAndCorruptedFramesAreDropped() {
        val big = ByteArray(5 + 4096).also { it[0] = 0x5A; it[1] = 0x10; it[2] = 0x00 }
        val s = MbbStream()
        assertTrue(s.feed(big).isEmpty())
        assertEquals(1, s.feed(battery(4)).size)
        repeat(5000) { j ->
            val r = Random(j)
            val f = battery(5)
            f[1 + r.nextInt(f.size - 1)] = r.nextInt(256).toByte()
            Mbb.decode(f) // 落ちなければよい
            MbbStream().feed(f)
        }
    }

    @Test fun redactionAndParsersSurviveRandomTlvs() {
        val r = Random(6)
        repeat(5000) {
            val tlvs = List(r.nextInt(6)) { MbbTlv(r.nextInt(256), ByteArray(r.nextInt(12)) { r.nextInt(256).toByte() }) }
            val ops = listOf(Mbb.VERSION, Mbb.BATTERY, Mbb.BATTERY_NOTIFY, Mbb.PEERS, Mbb.PREFERRED, Mbb.HOST_ACTION, 0x2B36, 0x2B40)
            val op = ops[r.nextInt(ops.size)]
            val p = MbbPacket(op shr 8, op and 0xff, tlvs)
            MbbRedact.describe(p)
            MbbBattery.of(p)
            EyewearCommands.modelId(p)
            EyewearCommands.softwareVersion(p)
            PairedHost.parse(p)
            Mbb.allowed(p)
        }
    }
}
