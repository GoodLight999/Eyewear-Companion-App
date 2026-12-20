package io.github.goodlight999.eyewear

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import androidx.test.core.app.ApplicationProvider
import io.github.goodlight999.eyewear.audio.AudioCapture
import io.github.goodlight999.eyewear.bt.HeadsetLink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow

/** 録音の開き方。メガネのマイク（音声認識モード）とスマホのマイクへの切り替え、権限がないとき。 */
@RunWith(RobolectricTestRunner::class)
class AudioCaptureTest {
    private lateinit var app: Application
    private lateinit var proxy: BluetoothHeadset

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        proxy = Shadow.newInstanceOf(BluetoothHeadset::class.java)
        shadowOf(adapter).setProfileProxy(BluetoothProfile.HEADSET, proxy)
        val dev = adapter.getRemoteDevice("AA:00:00:00:00:01")
        shadowOf(dev).setName("HUAWEI Eyewear")
        shadowOf(proxy).addConnectedDevice(dev)
    }

    @Test fun withoutRecordPermissionNothingOpens() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        val cap = AudioCapture(app, HeadsetLink(app))
        assertFalse(cap.start(MicSource.GLASSES))
        assertFalse(cap.usingGlassesMic)
        // メガネの通話用経路は開いていない
        assertFalse(proxy.connectedDevices.any { proxy.isAudioConnected(it) })
    }

    @Test fun glassesMicOpensByVoiceRecognitionAndClosesOnStop() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.RECORD_AUDIO)
        val cap = AudioCapture(app, HeadsetLink(app))
        assertTrue(cap.start(MicSource.GLASSES, GlassesMicMethod.VOICE_RECOGNITION))
        assertTrue(cap.usingGlassesMic)
        assertEquals("音声認識モード", cap.methodUsed)
        assertNotNull(cap.read())
        cap.stop()
        assertNull(cap.read())
        assertFalse(proxy.connectedDevices.any { proxy.isAudioConnected(it) })
    }

    @Test fun phoneMicIsUsedWhenTheGlassesAreAbsent() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.RECORD_AUDIO)
        proxy.connectedDevices.toList().forEach { shadowOf(proxy).removeDevice(it) }
        val cap = AudioCapture(app, HeadsetLink(app))
        assertTrue(cap.start(MicSource.GLASSES))
        assertFalse(cap.usingGlassesMic)
        assertEquals("スマホのマイク", cap.methodUsed)
        cap.stop()
    }

    @Test fun communicationFallsBackAndRestoresTheAudioModeWithoutTheGlasses() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.RECORD_AUDIO)
        proxy.connectedDevices.toList().forEach { shadowOf(proxy).removeDevice(it) }
        val am = app.getSystemService(android.media.AudioManager::class.java)
        am.mode = android.media.AudioManager.MODE_NORMAL
        val cap = AudioCapture(app, HeadsetLink(app))
        assertTrue(cap.start(MicSource.GLASSES, communication = true))
        assertFalse(cap.inCommunication)
        // 通話経路を開けなかったので、音声モードは元のまま
        assertEquals(android.media.AudioManager.MODE_NORMAL, am.mode)
        assertNotNull(cap.read())
        cap.stop()
        assertNull(cap.read())
    }
}
