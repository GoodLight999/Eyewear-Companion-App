package io.github.goodlight999.eyewear.core

import kotlin.test.*

class ReviewFixesTest {
    @Test fun picksNamedGlassesFirst() {
        val list = listOf<Pair<String?, String>>("HUAWEI Eyewear" to "AA:00", "Buds" to "BB:00")
        assertEquals("AA:00", DevicePick.automatic(list))
    }

    @Test fun twoNamedGlassesAreAmbiguous() {
        val list = listOf<Pair<String?, String>>("HUAWEI Eyewear" to "AA:00", "Eyewear 2" to "CC:00")
        assertNull(DevicePick.automatic(list))
    }

    @Test fun renamedGlassesFoundWhenOnlyOneConnected() {
        val list = listOf<Pair<String?, String>>("わたしのメガネ" to "AA:00", "Speaker" to "BB:00", null to "CC:00")
        assertEquals("AA:00", DevicePick.suggestion(list, setOf("aa:00")))
        assertNull(DevicePick.suggestion(list, setOf("AA:00", "BB:00")))
        assertNull(DevicePick.suggestion(list, emptySet()))
    }

    @Test fun loneHeadsetIsOnlyASuggestion() {
        val buds = listOf("EarFun Free Pro 3" to "BB:00")
        assertNull(DevicePick.automatic(buds))
        assertEquals("BB:00", DevicePick.suggestion(buds, setOf("BB:00")))
        val paired = buds + ("HUAWEI Eyewear" to "AA:00")
        assertNull(DevicePick.suggestion(paired, setOf("BB:00")))
        assertNull(DevicePick.automatic(listOf(null to "CC:00")))
    }

    @Test fun unknownPayloadDoesNotRevealDeviceName() {
        val frame = MbbPacket(43, 77, listOf(MbbTlv(9, "MyPhone".encodeToByteArray())))
        assertTrue("9:<7バイト伏せ>" in MbbRedact.describe(frame))
    }

    @Test fun redactsAddressesAndNames() {
        val peer = MbbPacket(0x2B, 0x31, listOf(
            MbbTlv(2, byteArrayOf(1)), MbbTlv(4, byteArrayOf(1, 2, 3, 4, 5, 6)), MbbTlv(5, byteArrayOf(1)),
            MbbTlv(9, "Pixel".encodeToByteArray()),
        ))
        val s = MbbRedact.describe(peer)
        assertTrue("010203040506" !in s)
        assertTrue("506978656c" !in s.lowercase())
        assertTrue("4:<6バイト伏せ>" in s && "9:<5バイト伏せ>" in s && "5:01" in s, s)

        val ver = MbbPacket(0x01, 0x07, listOf(
            MbbTlv(7, "1.0.0.100".encodeToByteArray()), MbbTlv(9, "SN12345".encodeToByteArray()),
            MbbTlv(10, "EVI-CG010 000139".encodeToByteArray()),
        ))
        val v = MbbRedact.describe(ver)
        assertTrue("9:<7バイト伏せ>" in v, v)
        assertTrue("10:" + "EVI-CG010 000139".encodeToByteArray().toHex() in v, v)

        val unknown = MbbPacket(0x2B, 0x40, listOf(MbbTlv(1, ByteArray(6) { 7 }), MbbTlv(2, byteArrayOf(3))))
        val u = MbbRedact.describe(unknown)
        assertTrue("1:<6バイト伏せ>" in u && "2:03" in u, u)
        assertEquals("01 08 1:50", MbbRedact.describe(MbbPacket(1, 8, listOf(MbbTlv(1, byteArrayOf(0x50))))))
    }

    @Test fun handPlacedFilesNeedExactSize() {
        assertTrue(handPlacedMatches(550_123L, 550_123L))
        assertFalse(handPlacedMatches(550_122L, 550_123L))
        assertFalse(handPlacedMatches(550_123L, null))
        assertFalse(handPlacedMatches(0L, 0L))
    }

    @Test fun handPlacedFileOverFailedRecordIsUsable() {
        val failed = DownloadState(7, active = false, successful = false, bytes = 1000, total = 550_123)
        val running = DownloadState(8, active = true, successful = false, bytes = 1000, total = 550_123)
        val done = DownloadState(9, active = false, successful = true, bytes = 550_123, total = 550_123)
        // 失敗した記録が残っていても、大きさを確かめた印と一致すれば使う
        assertTrue(localFileReady(550_123, failed, 550_123))
        assertFalse(localFileReady(550_123, failed, null))
        assertFalse(localFileReady(550_123, failed, 550_000))
        // 取得中は使わない
        assertFalse(localFileReady(550_123, running, 550_123))
        // 完了した記録はそれだけで使う。記録がなければ印だけで判定
        assertTrue(localFileReady(550_123, done, null))
        assertTrue(localFileReady(550_123, null, 550_123))
        assertFalse(localFileReady(550_123, null, null))
        assertFalse(localFileReady(0, null, 0))
    }
}
