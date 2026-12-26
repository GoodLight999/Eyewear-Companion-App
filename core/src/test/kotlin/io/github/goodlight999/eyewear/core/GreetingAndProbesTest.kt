package io.github.goodlight999.eyewear.core

import kotlin.test.*

/** 挨拶のオン・オフと、診断画面で送る読むだけの問い合わせ。 */
class GreetingAndProbesTest {
    @Test fun greetingWriteIsOnOffOnTagOne() {
        assertEquals("5a0006002b0e010101", EyewearCommands.greetingWrite(true).encode().toHex().dropLast(4))
        assertEquals("5a0006002b0e010100", EyewearCommands.greetingWrite(false).encode().toHex().dropLast(4))
        assertTrue(Mbb.allowed(EyewearCommands.greetingWrite(true)))
        assertTrue(Mbb.allowed(EyewearCommands.greetingWrite(false)))
        assertFalse(Mbb.allowed(MbbPacket.write(Mbb.GREETING_SET, 1 to 2)))
        assertFalse(Mbb.allowed(MbbPacket.write(Mbb.GREETING_SET, 2 to 1)))
        assertEquals(true, MbbPacket.write(Mbb.GREETING_READ, 1 to 1).switchValue())
    }

    @Test fun everyDiagnosticProbeIsAllowedAndOnlyReads() {
        val probes = EyewearCommands.diagnosticProbes()
        assertEquals(listOf(Mbb.HOLD_READ, Mbb.QUIET_VOLUME_READ, Mbb.RING_READ, Mbb.RING_READ, Mbb.LANGUAGE_READ), probes.map { it.op })
        for (p in probes) {
            assertTrue(Mbb.allowed(p), p.toString())
            assertEquals(p.op, Mbb.decode(p.encode())?.op)
        }
        assertEquals(listOf(0, 1), probes.filter { it.op == Mbb.RING_READ }.map { it.scalar(1) })
    }

    @Test fun ringingAndLanguageWritesAreNotAllowed() {
        // 鳴らす・止める（2B 5D）と、言語の書き込み（0C 01）は送らない
        assertFalse(Mbb.allowed(MbbPacket.write(0x2B5D, 1 to 0)))
        assertFalse(Mbb.allowed(MbbPacket.write(0x0C01, 1 to 0)))
        assertFalse(Mbb.allowed(MbbPacket.write(Mbb.RING_READ, 1 to 2)))
        assertFalse(Mbb.allowed(MbbPacket.read(Mbb.LANGUAGE_READ, 1)))
        assertFalse(Mbb.allowed(MbbPacket.read(Mbb.QUIET_VOLUME_READ, 1, 2)))
        assertFalse(Mbb.allowed(MbbPacket.read(Mbb.HOLD_READ, 1, 2, 3, 4)))
    }

    @Test fun diagnosticsShowsLanguageAndRingRepliesButStillHidesOthers() {
        val lang = MbbPacket(0x0C, 0x02, listOf(MbbTlv(1, "ja-JP".encodeToByteArray())))
        assertTrue(MbbRedact.describe(lang).contains("ja-JP".encodeToByteArray().toHex()))
        val ring = MbbPacket(0x2B, 0x5E, listOf(MbbTlv(2, byteArrayOf(0, 1))))
        assertTrue(MbbRedact.describe(ring).contains("2:0001"))
        val other = MbbPacket(0x2B, 0x23, listOf(MbbTlv(1, "secret".encodeToByteArray())))
        assertFalse(MbbRedact.describe(other).contains("secret".encodeToByteArray().toHex()))
    }
}
