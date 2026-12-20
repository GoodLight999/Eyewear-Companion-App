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
import android.media.audiofx.AcousticEchoCanceler
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.goodlight999.eyewear.GlassesMicMethod
import io.github.goodlight999.eyewear.MicSource
import io.github.goodlight999.eyewear.bt.HeadsetLink
import kotlinx.coroutines.delay
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 16kHz モノラルで録音して、512サンプル（32ms）ずつ float で渡す。
 *
 * GLASSES のときはメガネのマイク（Bluetooth の通話用経路 SCO）を開く。開き方は2通り。
 * - 音声認識モード: BluetoothHeadset.startVoiceRecognition。メガネのダブルタップへの正式な応えにもなる
 * - 通話経路: AudioManager.setCommunicationDevice で SCO を選ぶ
 * SCO はメガネの電池を余計に使うので、使い終わったらすぐ閉じる。
 *
 * 読み取りは専用の高優先スレッドで行い、[read] はその列から取り出す。
 * 書き起こし・翻訳・読み上げの合成で CPU が混んでも、録音の取りこぼし（音の欠け）が起きないようにするため。
 * 端末にエコーキャンセラーがあれば有効にする（スマホから鳴った音を拾いにくくする）。
 */
class AudioCapture(private val context: Context, private val headset: HeadsetLink? = null) {
    private val am = context.getSystemService(AudioManager::class.java)
    private var record: AudioRecord? = null
    private var commSet = false
    private var vrDevice: BluetoothDevice? = null
    private var selectedAddress = ""
    private var previousMode: Int? = null

    @Volatile private var running = false
    private var reader: Thread? = null
    private var aec: AcousticEchoCanceler? = null
    /** 読み取りスレッドが詰めた 512 サンプルずつの列。約30秒ぶんまで。 */
    private val frames = ArrayBlockingQueue<FloatArray>(QUEUE_FRAMES)
    @Volatile private var startedAt = 0L
    @Volatile private var framesRead = 0L
    @Volatile private var droppedFrames = 0L

    val frameSize = 512
    val sampleRate = 16000

    /** 直近の開き方（診断と記録用） */
    var methodUsed: String = ""
        private set
    /** メガネのマイクが開くまでにかかったミリ秒。開いていなければ -1 */
    var scoOpenMs: Long = -1
        private set

    val usingGlassesMic: Boolean get() = vrDevice != null || commSet

    /** エコーキャンセラーを有効にできたか（診断と記録用） */
    var echoCancel: Boolean = false
        private set

    /**
     * 録音を始めてから取りこぼした音のおおよその長さ（ミリ秒）。
     * 経過時間から見込んだ量より実際に読めた量が足りないぶんと、列があふれて捨てたぶんの合計。
     */
    val lostMs: Long
        get() {
            if (startedAt == 0L) return 0
            val expected = (SystemClock.elapsedRealtime() - startedAt) * sampleRate / 1000
            val behind = expected - framesRead * frameSize - SLACK_SAMPLES
            return (behind.coerceAtLeast(0) + droppedFrames * frameSize) * 1000 / sampleRate
        }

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
        communication: Boolean = false,
    ): Boolean {
        stop()
        return try {
            // 通話として開く: 音声モードを通話にしてから、通話経路でメガネのマイクを開く。
            // 読み上げも同じ通話の経路に流すと、メガネと端末のエコーキャンセルが効く。
            if (communication && source == MicSource.GLASSES) {
                previousMode = am.mode
                am.mode = AudioManager.MODE_IN_COMMUNICATION
            }
            val m = if (communication && source == MicSource.GLASSES) GlassesMicMethod.COMMUNICATION else method
            val ok = startCapture(source, m, glassesAddress, scoWaitMs)
            // メガネの通話経路を開けず、スマホのマイクに戻ったときは、音声モードも元に戻す
            if (previousMode != null && !commSet) {
                previousMode?.let { runCatching { am.mode = it } }
                previousMode = null
            }
            ok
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
                // 2秒ぶん持つ（読み取りが一瞬遅れても欠けないように）
                .setBufferSizeInBytes(maxOf(minBuf, sampleRate * 2 * 2))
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
        if (AcousticEchoCanceler.isAvailable()) {
            aec = runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
        }
        echoCancel = aec?.enabled == true
        rec.startRecording()
        check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        frames.clear()
        framesRead = 0
        droppedFrames = 0
        startedAt = SystemClock.elapsedRealtime()
        running = true
        reader = Thread({ readLoop(rec) }, "eyewear-mic").apply { isDaemon = true; start() }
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

    private fun readLoop(rec: AudioRecord) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val buf = ShortArray(frameSize)
        try {
            while (running) {
                var off = 0
                while (off < frameSize && running) {
                    val n = rec.read(buf, off, frameSize - off)
                    if (n <= 0) { running = false; break }
                    off += n
                }
                if (!running || off < frameSize) break
                val frame = FloatArray(frameSize) { buf[it] / 32768f }
                framesRead++
                // 使う側が30秒も遅れたら、古い音から捨てる
                while (!frames.offer(frame)) { frames.poll(); droppedFrames++ }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Recording stopped", e)
            running = false
        }
    }

    /** 列に溜まった音を捨てる（モデルの読み込みを待つあいだの音を、次の聞き取りに混ぜないため）。 */
    fun discardBuffered() = frames.clear()

    /** 1フレーム取り出す（届くまで待つ）。止まっていれば null。 */
    fun read(): FloatArray? {
        while (true) {
            frames.poll(50, TimeUnit.MILLISECONDS)?.let { return it }
            if (!running || record == null) return frames.poll()
        }
    }

    fun stop() {
        running = false
        reader?.let { runCatching { it.join(500) } }
        reader = null
        runCatching { aec?.release() }
        aec = null
        echoCancel = false
        frames.clear()
        startedAt = 0L
        record?.let {
            runCatching { it.stop() }
            it.release()
        }
        record = null
        closeGlassesMic()
        previousMode?.let { runCatching { am.mode = it } }
        previousMode = null
    }

    /** 通話として開けたか（音声モードが通話で、メガネの通話経路が選ばれている）。 */
    val inCommunication: Boolean get() = previousMode != null && commSet

    private fun closeGlassesMic() {
        if (commSet) {
            runCatching { am.clearCommunicationDevice() }
            commSet = false
        }
        vrDevice?.let { headset?.stopVoiceRecognition(it) }
        vrDevice = null
    }

    companion object {
        private const val TAG = "AudioCapture"
        private const val QUEUE_FRAMES = 940 // 約30秒
        /** 録音の開き始めの遅れと、AudioRecord の中に残っているぶん（2秒）を見込む */
        private const val SLACK_SAMPLES = 16000L * 5 / 2
    }
}
