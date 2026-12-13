package io.github.goodlight999.eyewear.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import io.github.goodlight999.eyewear.MicSource

/**
 * 16kHz モノラルで録音して、512サンプル（32ms）ずつ float で渡す。
 * GLASSES のときは Bluetooth の通話用経路（SCO）を開いてメガネのマイクを使う。
 * SCO はメガネの電池を余計に使うので、使い終わったらすぐ閉じる。
 */
class AudioCapture(private val context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private var record: AudioRecord? = null
    private var scoOpened = false

    @Volatile private var running = false

    val frameSize = 512
    val sampleRate = 16000

    @SuppressLint("MissingPermission")
    fun start(source: MicSource): Boolean {
        stop()
        if (source == MicSource.GLASSES) scoOpened = openBluetoothMic()
        val audioSource = when {
            source == MicSource.GLASSES && scoOpened -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
            else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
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
            Log.e(TAG, "AudioRecord init failed", e); closeBluetoothMic(); return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); closeBluetoothMic(); return false }
        if (scoOpened) {
            am.communicationDevice?.let { rec.setPreferredDevice(it) }
        }
        rec.startRecording()
        record = rec
        running = true
        return true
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
        closeBluetoothMic()
    }

    val usingGlassesMic: Boolean get() = scoOpened

    private fun openBluetoothMic(): Boolean {
        val dev = am.availableCommunicationDevices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        } ?: return false
        return runCatching { am.setCommunicationDevice(dev) }.getOrDefault(false)
    }

    private fun closeBluetoothMic() {
        if (scoOpened) {
            runCatching { am.clearCommunicationDevice() }
            scoOpened = false
        }
    }

    companion object { private const val TAG = "AudioCapture" }
}
