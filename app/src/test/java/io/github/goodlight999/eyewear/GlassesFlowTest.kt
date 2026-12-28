package io.github.goodlight999.eyewear

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import androidx.test.core.app.ApplicationProvider
import io.github.goodlight999.eyewear.core.HostAction
import io.github.goodlight999.eyewear.core.Mbb
import io.github.goodlight999.eyewear.core.Side
import io.github.goodlight999.eyewear.core.TapAction
import io.github.goodlight999.eyewear.core.toHex
import io.github.goodlight999.eyewear.glasses.GlassesController
import io.github.goodlight999.eyewear.glasses.GlassesState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothDevice
import org.robolectric.util.ReflectionHelpers

/** 偽物のメガネを相手に、読み取り・書き込み・切断・診断の記録を通す。 */
@RunWith(RobolectricTestRunner::class)
class GlassesFlowTest {
    private lateinit var app: Application
    private lateinit var device: BluetoothDevice
    private val fakes = ArrayList<FakeGlasses>()

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        device = adapter.getRemoteDevice("AA:BB:CC:DD:EE:01")
        shadowOf(device).setName("HUAWEI Eyewear")
        shadowOf(adapter).setBondedDevices(setOf(device))
        val s = Settings(app)
        s.glassesAddress = ""
        s.glassesReplyMs = 300
        s.sppChannel = SppChannel.SDP
        waitIdle()
        GlassesController.select(app, "")
        GlassesController.clearRaw()
        AppState.clear()
    }

    @After fun tearDown() {
        waitIdle()
        fakes.forEach { runCatching { it.dropAfterRequests = 0 } }
    }

    /** 次の接続で使われるソケットを用意し、その向こうに偽物を置く。 */
    private fun arm(configure: FakeGlasses.() -> Unit = {}): FakeGlasses {
        val socket = Shadow.newInstanceOf(BluetoothSocket::class.java)
        ReflectionHelpers.setStaticField(ShadowBluetoothDevice::class.java, "bluetoothSocket", socket)
        return FakeGlasses(socket).apply(configure).start().also { fakes += it }
    }

    private fun waitIdle(timeoutMs: Long = 20_000): GlassesState {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val st = GlassesController.state.value
            if (!st.busy) return st
            Thread.sleep(20)
        }
        throw AssertionError("メガネとのやりとりが終わりません: ${GlassesController.state.value.lastResult}")
    }

    private fun readAll(detail: Boolean = false): GlassesState {
        GlassesController.readAll(app, detail)
        return waitIdle()
    }

    @Test fun readsEverythingFromTheGlasses() {
        val fake = arm()
        val st = readAll()
        assertFalse(st.lastResult, st.failed)
        assertTrue(st.lastResult, st.lastResult.contains("読めました"))
        assertEquals(80, st.battery?.left)
        assertEquals(82, st.battery?.right)
        assertEquals("000139", st.modelId)
        assertEquals("1.0.0.100", st.version)
        assertEquals(TapAction.ASSISTANT, st.doubleTap[Side.LEFT])
        assertEquals(TapAction.PLAY_PAUSE, st.doubleTap[Side.RIGHT])
        assertEquals(true, st.wear)
        assertEquals(true, st.multi)
        assertEquals(2, st.hosts.size)
        assertEquals(false, st.pairing)
        // 送ったものはすべて、送ってよい命令の一覧に入っている
        assertTrue(fake.received.isNotEmpty())
        assertTrue(fake.received.all { Mbb.allowed(it) })
    }

    @Test fun repliesSplitIntoBytesWithGarbageAndNotificationsStillRead() {
        arm {
            chunk = 1
            garbageBefore = byteArrayOf(0x5A, 0x0F, 0xFF.toByte(), 0x01, 0x02)
            notifyBeforeReply = true
        }
        val st = readAll()
        assertFalse(st.lastResult, st.failed)
        assertEquals("000139", st.modelId)
        assertEquals(TapAction.PLAY_PAUSE, st.doubleTap[Side.RIGHT])
        assertEquals(2, st.hosts.size)
    }

    @Test fun strayHeaderThatLooksLikeAFrameIsDroppedWhenTheReplyTimesOut() {
        // 5A 長さ 00 まで本物と同じ形のゴミ。届いたバイトだけでは見分けられないので、返事を待ちきったときに区切り直す
        arm { garbageBefore = byteArrayOf(0x5A, 0x00, 0x30, 0x00) }
        val st = readAll(detail = true)
        assertFalse(st.lastResult, st.failed)
        assertEquals("000139", st.modelId)
        assertEquals(80, st.battery?.left)
        assertTrue(st.raw.joinToString("\n"), st.raw.any { it.contains("区切り直し") })
    }

    @Test fun silentGlassesEndQuicklyWithAMessage() {
        arm { silent = true }
        val t0 = System.currentTimeMillis()
        val st = readAll()
        assertTrue(st.lastResult, st.lastResult.contains("返事がありませんでした"))
        assertTrue("時間がかかりすぎ: ${System.currentTimeMillis() - t0}ms", System.currentTimeMillis() - t0 < 8000)
        assertNull(st.modelId)
    }

    @Test fun disconnectInTheMiddleDoesNotHang() {
        arm { dropAfterRequests = 3 }
        val st = readAll()
        assertFalse(st.busy)
        assertEquals(80, st.battery?.left)
        assertEquals("000139", st.modelId)
    }

    @Test fun unreachableGlassesReportFailure() {
        val socket = Shadow.newInstanceOf(BluetoothSocket::class.java)
        socket.close()
        ReflectionHelpers.setStaticField(ShadowBluetoothDevice::class.java, "bluetoothSocket", socket)
        val st = readAll()
        assertTrue(st.lastResult, st.failed)
        assertTrue(st.lastResult, st.lastResult.contains("失敗"))
    }

    @Test fun diagnosticsLogShowsRepliesButHidesAddressesAndNames() {
        val fake = arm()
        val st = readAll(detail = true)
        val log = st.raw.joinToString("\n")
        assertTrue(log, log.contains("←"))
        for (mac in fake.hostMacs) assertFalse(log, log.contains(mac.toHex()))
        for (name in fake.hostNames) {
            assertFalse(log, log.contains(name))
            assertFalse(log, log.contains(name.encodeToByteArray().toHex()))
        }
    }

    @Test fun diagnosticsAlsoAsksTheUncheckedSettingsButOnlyReads() {
        val fake = arm()
        val st = readAll(detail = true)
        val ops = fake.received.map { it.op }
        for (op in listOf(Mbb.QUIET_VOLUME_READ, Mbb.RING_READ, Mbb.LANGUAGE_READ)) assertTrue(ops.toString(), op in ops)
        assertTrue(fake.received.any { it.op == Mbb.HOLD_READ && it.tlvs.map { t -> t.tag } == listOf(1, 2, 3) })
        // 鳴らす命令（2B 5D）や言語の書き込み（0C 01）は送らない
        assertTrue(ops.none { it == 0x2B5D || it == 0x0C01 })
        assertTrue(fake.received.all { Mbb.allowed(it) })
        val log = st.raw.joinToString("\n")
        assertTrue(log, log.contains("ja-JP".encodeToByteArray().toHex()))
    }

    @Test fun homeReadDoesNotSendTheDiagnosticQuestions() {
        val fake = arm()
        readAll(detail = false)
        val ops = fake.received.map { it.op }
        assertTrue(ops.toString(), ops.none { it == Mbb.QUIET_VOLUME_READ || it == Mbb.RING_READ || it == Mbb.LANGUAGE_READ })
    }

    @Test fun greetingIsReadAndCanBeTurnedOff() {
        arm()
        assertEquals(true, readAll().greeting)
        val fake = arm()
        GlassesController.setGreeting(app, false)
        val st = waitIdle()
        assertTrue(st.lastResult, st.lastResult.contains("反映されました"))
        assertEquals(0, fake.values["greeting"])
        assertEquals(false, st.greeting)
    }

    @Test fun homeReadDoesNotLogReplyContents() {
        arm()
        val st = readAll(detail = false)
        assertFalse(st.raw.joinToString("\n"), st.raw.any { it.startsWith("←") })
    }

    @Test fun doubleTapWriteIsReadBackAndConfirmed() {
        arm()
        readAll()
        val fake = arm()
        GlassesController.setDoubleTap(app, Side.LEFT, TapAction.PLAY_PAUSE)
        val st = waitIdle()
        assertTrue(st.lastResult, st.lastResult.contains("反映されました"))
        assertEquals(1, fake.values["tapL"])
        assertEquals(TapAction.PLAY_PAUSE, st.doubleTap[Side.LEFT])
    }

    @Test fun writesAreRefusedForAnotherModel() {
        arm { modelString = "SOMETHING 000999" }
        readAll()
        val fake = arm { modelString = "SOMETHING 000999" }
        GlassesController.setWear(app, false)
        val st = waitIdle()
        assertTrue(st.lastResult, st.failed)
        assertTrue(fake.received.none { it.op == Mbb.WEAR_SET })
        assertEquals(1, fake.values["wear"])
    }

    @Test fun hostConnectIsSentToTheChosenPhoneOnly() {
        arm()
        val before = readAll()
        val target = before.hosts.single { it.applied(HostAction.CONNECT) == false }
        val fake = arm()
        GlassesController.changeHost(app, target, HostAction.CONNECT)
        val st = waitIdle()
        assertTrue(st.lastResult, st.lastResult.contains("反映されました"))
        val sent = fake.received.filter { it.op == Mbb.HOST_ACTION }
        assertEquals(1, sent.size)
        assertTrue(sent.single().tlvs.single().value.contentEquals(fake.hostMacs[1]))
    }
}
