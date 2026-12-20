package io.github.goodlight999.eyewear

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import androidx.test.core.app.ApplicationProvider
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

/** 通話用プロファイル（HFP）の偽物で、メガネの呼び出しへの応え方を確かめる。 */
@RunWith(RobolectricTestRunner::class)
class HeadsetLinkTest {
    private lateinit var app: Application
    private lateinit var adapter: BluetoothAdapter
    private lateinit var proxy: BluetoothHeadset

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        adapter = app.getSystemService(BluetoothManager::class.java).adapter
        proxy = Shadow.newInstanceOf(BluetoothHeadset::class.java)
        shadowOf(adapter).setProfileProxy(BluetoothProfile.HEADSET, proxy)
    }

    private fun connect(address: String, name: String) = adapter.getRemoteDevice(address).also {
        shadowOf(it).setName(name)
        shadowOf(proxy).addConnectedDevice(it)
    }

    @Test fun withoutPermissionNothingIsTouched() = runBlocking {
        connect("AA:00:00:00:00:01", "HUAWEI Eyewear")
        val link = HeadsetLink(app)
        assertNull(link.glasses(""))
        assertFalse(link.acknowledge(""))
    }

    @Test fun picksTheGlassesByNameOrAddress() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        connect("AA:00:00:00:00:01", "HUAWEI Eyewear")
        connect("BB:00:00:00:00:02", "Earbuds")
        val link = HeadsetLink(app)
        assertEquals("AA:00:00:00:00:01", link.glasses("")?.address)
        assertEquals("BB:00:00:00:00:02", link.glasses("bb:00:00:00:00:02")?.address)
        assertNull(link.glasses("CC:00:00:00:00:03"))
    }

    @Test fun renamedGlassesAreNotPickedAutomatically() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        connect("AA:00:00:00:00:01", "わたしのメガネ")
        val link = HeadsetLink(app)
        assertNull(link.glasses(""))
        assertNotNull(link.glasses("AA:00:00:00:00:01"))
    }

    @Test fun answeringTheGlassesOpensAndClosesTheMic() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        val dev = connect("AA:00:00:00:00:01", "HUAWEI Eyewear")
        val link = HeadsetLink(app)
        assertTrue(link.acknowledge(""))
        // 応えたあとは通話用経路を閉じている
        assertFalse(proxy.isAudioConnected(dev))
        val ms = link.startVoiceRecognition(dev, 1000)
        assertNotNull(ms)
        assertTrue(proxy.isAudioConnected(dev))
        // すでに開いているときは二重に開かない
        assertNull(link.startVoiceRecognition(dev, 1000))
        link.stopVoiceRecognition(dev)
        assertFalse(proxy.isAudioConnected(dev))
    }

    @Test fun answeringFailsWhenTheGlassesAreNotConnected() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        val link = HeadsetLink(app)
        assertFalse(link.acknowledge(""))
        assertFalse(link.acknowledge("AA:00:00:00:00:01"))
    }
}
