package io.github.goodlight999.eyewear.core

import kotlin.test.*

class EyewearHubTest {
    private fun peer(index: Int, mac: Int = index) = MbbPacket(43, 49, listOf(
        MbbTlv(2, byteArrayOf(0, 2)), MbbTlv(3, byteArrayOf(index.toByte())),
        MbbTlv(4, byteArrayOf(mac.toByte(), 2, 3, 4, 5, 6)), MbbTlv(5, byteArrayOf(9)),
        MbbTlv(7, byteArrayOf(0)), MbbTlv(8, byteArrayOf(1)), MbbTlv(9, "PC".encodeToByteArray())
    ))

    @Test fun completeHostListRequired() {
        assertTrue(PairedHost.complete(listOf(peer(0))).isEmpty())
        assertTrue(PairedHost.complete(listOf(peer(0), peer(1, 0))).isEmpty())
        assertNull(PairedHost.parse(peer(2)))
        val hosts = PairedHost.complete(listOf(peer(1), peer(0), peer(1)))
        assertEquals(2, hosts.size)
        assertNotEquals(hosts.first().label, hosts.last().label)
        val h = hosts.first()
        assertEquals(true, h.applied(HostAction.CONNECT))
        assertFailsWith<IllegalArgumentException> { h.command(HostAction.CONNECT) }
        val p = h.command(HostAction.DISCONNECT)
        assertTrue(Mbb.allowed(p))
        assertEquals(0x2B33, p.op)
        assertContentEquals(byteArrayOf(0, 2, 3, 4, 5, 6), p.field(2))
        assertEquals(0x2B32, h.command(HostAction.PREFER).op)
        assertFalse(Mbb.allowed(MbbPacket(43, 51, listOf(MbbTlv(3, ByteArray(6))))))
    }

    @Test fun supportedSwitchesAndCommands() {
        assertEquals("5a0006002b2e01010127e5", EyewearCommands.multiWrite(true).encode().toHex())
        assertEquals("5a0006002b870101013ee4", EyewearCommands.volumeWrite(true).encode().toHex())
        assertNull(MbbPacket.write(Mbb.WEAR_READ, 1 to 3).switchValue())
        assertEquals(false, MbbPacket.write(Mbb.HOLD_READ, 4 to 255).switchValue(4, 0, 255))
        assertFalse(Mbb.allowed(MbbPacket.write(Mbb.PAIR_NEW, 1 to 0)))
        assertFalse(Mbb.allowed(MbbPacket.read(0x7777)))
        assertFalse(Mbb.allowed(MbbPacket.write(Mbb.MULTIPOINT_SET, 1 to 3)))
        assertFalse(isEvian("00014F"))
        assertFalse(isEvian("ZCA0"))
        for (p in listOf(EyewearCommands.multiRead(), EyewearCommands.multiWrite(false),
            EyewearCommands.volumeRead(), EyewearCommands.volumeWrite(true), EyewearCommands.pairRead(),
            EyewearCommands.pairNew(), EyewearCommands.peersRead(), EyewearCommands.holdRejectWrite(true))) {
            assertTrue(Mbb.allowed(p))
            assertEquals(p.op, Mbb.decode(p.encode())?.op)
        }
    }
}
