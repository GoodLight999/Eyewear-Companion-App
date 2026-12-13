package io.github.goodlight999.eyewear.bt

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import io.github.goodlight999.eyewear.core.DevicePick
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Bluetooth の通話用プロファイル（HFP）を通したメガネとのやりとり。
 *
 * メガネのダブルタップに「音声アシスタント」を割り当てると、メガネは AT+BVRA=1 を送る。
 * Android はそれを受けて音声コマンドの画面（VOICE_COMMAND）を開き、5秒以内に
 * アプリが startVoiceRecognition で応えるのを待つ。応えないと失敗としてメガネに返し、
 * その5秒のあいだは次の呼び出しを受け付けない（AOSP HeadsetService の sStartVrTimeoutMs = 5000）。
 * ここで startVoiceRecognition を呼ぶと、その応えになり、同時にメガネのマイク（SCO）が開く。
 */
class HeadsetLink(context: Context) {
    private val app = context.applicationContext
    private val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
    @Volatile private var proxy: BluetoothHeadset? = null

    fun hasPermission(): Boolean =
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** 通話用プロファイルの窓口。2秒で取れなければ null。 */
    suspend fun headset(): BluetoothHeadset? {
        proxy?.let { return it }
        val a = adapter ?: return null
        if (!hasPermission()) return null
        return withTimeoutOrNull(2000) {
            suspendCancellableCoroutine { cont ->
                val ok = a.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, p: BluetoothProfile) {
                        val h = p as BluetoothHeadset
                        proxy = h
                        if (cont.isActive) cont.resume(h)
                    }
                    override fun onServiceDisconnected(profile: Int) { proxy = null }
                }, BluetoothProfile.HEADSET)
                if (!ok && cont.isActive) cont.resume(null)
            }
        }
    }

    /**
     * つながっているメガネ。address が空なら、名前に Eyewear を含む機器が1台のときだけ選ぶ。
     * そういう機器がなく、通話用につながっている機器が1台だけならそれを選ぶ（名前を変えたメガネのため）。
     */
    @SuppressLint("MissingPermission")
    suspend fun glasses(address: String): BluetoothDevice? {
        val h = headset() ?: return null
        val devices = runCatching { h.connectedDevices }.getOrDefault(emptyList())
        if (address.isNotBlank()) return devices.firstOrNull { it.address.equals(address, ignoreCase = true) }
        val picked = DevicePick.pick(devices.map { runCatching { it.name }.getOrNull() to it.address },
            devices.map { it.address }.toSet()) ?: return null
        return devices.firstOrNull { it.address == picked }
    }

    @SuppressLint("MissingPermission")
    fun voiceRecognitionSupported(device: BluetoothDevice): Boolean? =
        runCatching { proxy?.isVoiceRecognitionSupported(device) }.getOrNull()

    @SuppressLint("MissingPermission")
    fun audioConnected(device: BluetoothDevice): Boolean =
        runCatching { proxy?.isAudioConnected(device) == true }.getOrDefault(false)

    /**
     * 音声認識モードを始め、メガネのマイクが開くまで待つ。
     * 戻り値は開くまでのミリ秒。始められなかったか、waitMs 以内に開かなければ null。
     */
    @SuppressLint("MissingPermission")
    suspend fun startVoiceRecognition(device: BluetoothDevice, waitMs: Long): Long? {
        val h = headset() ?: return null
        val t0 = SystemClock.elapsedRealtime()
        if (audioConnected(device)) return null
        if (!runCatching { h.startVoiceRecognition(device) }.getOrDefault(false)) return null
        var opened = false
        try {
            while (SystemClock.elapsedRealtime() - t0 < waitMs) {
                if (audioConnected(device)) {
                    opened = true
                    return SystemClock.elapsedRealtime() - t0
                }
                delay(50)
            }
            return null
        } finally {
            if (!opened) stopVoiceRecognition(device)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopVoiceRecognition(device: BluetoothDevice) {
        runCatching { proxy?.stopVoiceRecognition(device) }
    }

    /**
     * メガネの呼び出しに応えるだけ（マイクはスマホを使うとき）。
     * 一瞬だけ通話用経路が開き、すぐ閉じる。これで次のダブルタップを5秒待たずに受け付けられる。
     */
    suspend fun acknowledge(address: String): Boolean {
        val dev = glasses(address) ?: return false
        val ok = startVoiceRecognition(dev, waitMs = 1500) != null
        if (ok) stopVoiceRecognition(dev)
        return ok
    }

    fun release() {
        proxy?.let { p -> runCatching { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, p) } }
        proxy = null
    }
}
