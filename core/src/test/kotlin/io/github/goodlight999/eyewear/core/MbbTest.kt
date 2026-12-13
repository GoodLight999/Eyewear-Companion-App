package io.github.goodlight999.eyewear.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 公開されている枠の見本（PairFree data/huawei/test_vectors.json）と1バイトずつ一致するか。 */
class MbbTest {
    private fun frame(op: Int, vararg f: Pair<Int, String>) =
        MbbPacket(op shr 8, op and 0xff, f.map { (t, v) -> MbbTlv(t, v.hexToBytes()) }).encode().toHex()

    @Test fun publishedVectors() {
        assertEquals("5a00050001080100f53d", frame(0x0108, 1 to ""))
        assertEquals("5a0006002b10010101a956", frame(0x2B10, 1 to "01"))
        assertEquals("5a0005002b110100772a", frame(0x2B11, 1 to ""))
        assertEquals("5a0009002bb40101080201025b08", frame(0x2BB4, 1 to "08", 2 to "02"))
        assertEquals("5a0009002bb401011802010170cc", frame(0x2BB4, 1 to "18", 2 to "01"))
        assertEquals("5a0009002bb401011803010367be", frame(0x2BB4, 1 to "18", 3 to "03"))
        assertEquals("5a000a002bb4010118020003009b3f", frame(0x2BB4, 1 to "18", 2 to "", 3 to ""))
        assertEquals("5a0006002bb101010025b5", frame(0x2BB1, 1 to "00"))
        assertEquals("5a0006002b6c010101a411", frame(0x2B6C, 1 to "01"))
        assertEquals("5a0006002b870101013ee4", frame(0x2B87, 1 to "01"))
        assertEquals("5a0006002b2e01010127e5", frame(0x2B2E, 1 to "01"))
    }

    @Test fun commandsMatchVectors() {
        assertEquals("5a0006002b10010101a956", EyewearCommands.wearWrite(true).encode().toHex())
        assertEquals("5a0005002b110100772a", EyewearCommands.wearRead().encode().toHex())
    }

    @Test fun decodeRoundTrip() {
        val p = Mbb.decode("5a0009002bb40101080201025b08".hexToBytes())
        assertNotNull(p)
        assertEquals(0x2BB4, p.op)
        assertEquals(8, p.scalar(1))
        assertEquals(2, p.scalar(2))
        assertNull(Mbb.decode("5a0009002bb40101080201025b09".hexToBytes()), "CRC が違えば捨てる")
    }

    @Test fun streamHandlesSplitsAndGarbage() {
        val a = "5a00050001080100f53d".hexToBytes()
        val b = "5a0006002b10010101a956".hexToBytes()
        val s = MbbStream()
        val all = byteArrayOf(0x11, 0x22) + a + b
        assertEquals(0, s.feed(all.copyOfRange(0, 7)).size)
        val got = s.feed(all.copyOfRange(7, all.size))
        assertEquals(listOf(0x0108, 0x2B10), got.map { it.op })
        assertEquals(2, s.dropped)
        // 壊れた枠のあとに正しい枠が来ても拾える
        val broken = "5a0006002b10010101a957".hexToBytes()
        assertEquals(listOf(0x2B11), s.feed(broken + "5a0005002b110100772a".hexToBytes()).map { it.op })
    }

    @Test fun battery() {
        val p = MbbPacket(1, 0x08, listOf(MbbTlv(1, byteArrayOf(63)), MbbTlv(2, byteArrayOf(85, 63, 29)), MbbTlv(3, byteArrayOf(0, 1, 0))))
        val b = MbbBattery.of(Mbb.decode(p.encode())!!)!!
        assertEquals(63, b.global); assertEquals(85, b.left); assertEquals(63, b.right); assertEquals(29, b.case)
        assertEquals(listOf(false, true, false), b.charging)
        // 範囲外（符号つきで負になる値）は「不明」にする
        val bad = MbbBattery.of(MbbPacket(1, 0x27, listOf(MbbTlv(2, byteArrayOf(-1, 50)))))!!
        assertNull(bad.left); assertEquals(50, bad.right); assertNull(bad.case)
        assertNull(MbbBattery.of(MbbPacket(0x2B, 0x10, emptyList())))
    }

    @Test fun eyewearWritesTouchOneSideOnly() {
        val w = EyewearCommands.doubleTapWrite(Side.RIGHT, TapAction.ASSISTANT)
        assertEquals(0x011F, w.op)
        assertEquals(listOf(2), w.tlvs.map { it.tag })
        assertEquals(0, w.scalar(2))
        assertEquals(0xFF, EyewearCommands.doubleTapWrite(Side.LEFT, TapAction.NONE).scalar(1))
        assertEquals(listOf(1, 2), EyewearCommands.doubleTapRead(EyewearProfile.EVIAN).tlvs.map { it.tag })
        assertEquals(listOf(3), EyewearCommands.doubleTapRead(EyewearProfile.GENTLE_MONSTER).tlvs.map { it.tag })
        assertEquals(1, EyewearCommands.swipeWrite(Side.LEFT, SwipeAction.TRACK).scalar(1))
        assertEquals(0, EyewearCommands.holdRejectWrite(true).scalar(4))
    }

    @Test fun modelId() {
        val p = MbbPacket(1, 7, listOf(MbbTlv(7, "1.0.0.123".encodeToByteArray()), MbbTlv(10, "HUAWEI Eyewear-000139\u0000".encodeToByteArray())))
        assertEquals("000139", EyewearCommands.modelId(p))
        assertEquals("1.0.0.123", EyewearCommands.softwareVersion(p))
    }

    @Test fun neverSendsDangerousServices() {
        assertFalse(Mbb.allowed(MbbPacket.read(0x010D)))
        assertFalse(Mbb.allowed(MbbPacket.read(0x0901)))
        assertFalse(Mbb.allowed(MbbPacket.read(0x0A01)))
        assertTrue(Mbb.allowed(EyewearCommands.batteryRead()))
    }

    @Test fun crcKnownValue() {
        // CRC-16/XMODEM の定番の確認値
        assertEquals(0x31C3, Mbb.crc16("123456789".encodeToByteArray()))
        assertContentEquals(byteArrayOf(0x5A), "5a".hexToBytes())
    }
}
