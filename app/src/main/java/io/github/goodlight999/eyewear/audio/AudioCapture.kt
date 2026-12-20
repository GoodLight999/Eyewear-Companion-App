package io.github.goodlight999.eyewear.audio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import io.github.goodlight999.eyewear.GlassesMicMethod
import io.github.goodlight999.eyewear.MicSource
import io.github.goodlight999.eyewear.bt.HeadsetLink
import kotlinx.coroutines.delay

/**
 * 16kHz モノラルで録音して、512サンプル（32ms）ずつ float で渡す。
 *
 * GLASSES のときはメガネのマイク（Bluetooth の通話用経路 SCO）を開く。開き方は2通り。
 * - 音声認識モード: BluetoothHeadset.startVoiceRecognition。メガネのダブルタップへの正式な応えにもなる
 * - 通話経路: AudioManager.setCommunicationDevice で SCO を選ぶ
 * SCO はメガネの電池を余計に使うので、使い終わったらすぐ閉じる。
 */
class AudioCapture(private val context: Context, private val headset: HeadsetLink? = null) {
    private val am = context.getSystemService(AudioManager::class.java)
    private var record: AudioRecord? = null
    private var commSet = false
    private var vrDevice: BluetoothDevice? = null
    private var selectedAddress = ""

    @Volatile private var running = false

    val frameSize = 512
    val sampleRate = 16000

    /** 直近の開き方（診断と記録用） */
    var methodUsed: String = ""
        private set
    /** メガネのマイクが開くまでにかかったミリ秒。開いていなければ -1 */
    var scoOpenMs: Long = -1
        private set

    val usingGlassesMic: Boolean get() = vrDevice != null || commSet

    /**
     * 録音を始める。GLASSES で開けなかったときは false ではなく、スマホのマイクで始めて
     * usingGlassesMic を false にする（呼び出し側で切替を伝える）。
     */
    @SuppressLint("MissingPermission")
    suspend fun start(
        source: MicSource,
        method: GlassesMicMethod = GlassesMicMethod.AUTO,
        glassesAddress: String = "",
        scoWaitMs: Long = 3000,
    ): Boolean {
        stop()
        return try {
            startCapture(source, method, glassesAddress, scoWaitMs)
        } catch (e: kotlinx.coroutines.CancellationException) {
            stop()
            throw e
        } catch (e: Exception) {
            stop()
            Log.e(TAG, "Recording failed", e)
            false
        }
    }

    private suspend fun startCapture(
        source: MicSource, method: GlassesMicMethod, glassesAddress: String, scoWaitMs: Long,
    ): Boolean {
        methodUsed = "スマホのマイク"
        scoOpenMs = -1
        // 録音の権限がなければ、メガネの通話用経路も開かずに終える（開いても録れない）
        if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "RECORD_AUDIO is not granted")
            return false
        }
        selectedAddress = glassesAddress
        if (source == MicSource.GLASSES) {
            if (selectedAddress.isBlank()) selectedAddress = headset?.glasses("")?.address.orEmpty()
            if (selectedAddress.isNotBlank()) openGlassesMic(method, selectedAddress, scoWaitMs)
        }

        val audioSource = if (usingGlassesMic) MediaRecorder.AudioSource.VOICE_COMMUNICATION
        else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord.Builder()
                .setAudioSource(audioSource)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, frameSize * 2 * 8))
                .build()
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord init failed", e); closeGlassesMic(); return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); closeGlassesMic(); return false }
        record = rec
        if (usingGlassesMic) {
            // 録音に使う入力機器を明示する（communicationDevice は出力側なので使わない）
            am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO &&
                    it.address.equals(selectedAddress, true) }
                ?.let { rec.setPreferredDevice(it) }
        }
        rec.startRecording()
        check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        running = true
        // 開いてすぐの SCO は無音のことがあるので少し待つ
        if (usingGlassesMic) delay(300)
        return true
    }

    private suspend fun openGlassesMic(method: GlassesMicMethod, address: String, scoWaitMs: Long) {
        val t0 = SystemClock.elapsedRealtime()
        if (method != GlassesMicMethod.COMMUNICATION && headset != null) {
            val dev = headset.glasses(address)
            if (dev != null) {
                val supported = headset.voiceRecognitionSupported(dev)
                if (method == GlassesMicMethod.VOICE_RECOGNITION || supported != false) {
                    val ms = headset.startVoiceRecognition(dev, scoWaitMs)
                    if (ms != null) {
                        vrDevice = dev
                        scoOpenMs = ms
                        methodUsed = "音声認識モード"
                    }
                }
            }
        }
        if (method == GlassesMicMethod.VOICE_RECOGNITION && vrDevice == null) return
        // 通話経路でも選んでおく。音声認識モードで開いたときも、録音先をはっきりさせるため
        val dev = am.availableCommunicationDevices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && (address.isBlank() || it.address.equals(address, true))
        }
        if (dev != null) {
            commSet = runCatching { am.setCommunicationDevice(dev) }.getOrDefault(false)
            if (commSet && vrDevice == null) {
                methodUsed = "通話経路"
                scoOpenMs = SystemClock.elapsedRealtime() - t0
            }
        }
    }

    /** ブロッキングで1フレーム読む。止まっていれば null。 */
    fun read(): FloatArray? {
        val rec = record ?: return null
        val buf = ShortArray(frameSize)
        var off = 0
        while (off < frameSize && running) {
            val n = rec.read(buf, off, frameSize - off)
            if (n <= 0) return null
            off += n
        }
        if (!running) return null
        return FloatArray(frameSize) { buf[it] / 32768f }
    }

    fun stop() {
        running = false
        record?.let {
            runCatching { it.stop() }
            it.release()
        }
        record = null
        closeGlassesMic()
    }

    private fun closeGlassesMic() {
        if (commSet) {
            runCatching { am.clearCommunicationDevice() }
            commSet = false
        }
        vrDevice?.let { headset?.stopVoiceRecognition(it) }
        vrDevice = null
    }

    companion object { private const val TAG = "AudioCapture" }
}
