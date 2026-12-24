package io.github.goodlight999.eyewear.online

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.media.audiofx.LoudnessEnhancer
import android.os.SystemClock
import android.util.Log
import io.github.goodlight999.eyewear.core.AutoVolume
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * オンラインの翻訳から届いた訳の声（24kHz の PCM）を流す。
 * 翻訳中はマイクと同じ通話の経路に流す（エコーキャンセルが効く）。端末の読み上げと同じ音量の決め方（手動の音量＋騒音での上乗せ）を使う。
 */
class OnlinePlayer(
    callRoute: Boolean,
    private val speed: Float,
    private val levelDb: () -> Float,
    private val sampleRate: Int = 24_000,
) {
    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var running = true
    /** 流し終わる見込みの時刻（経過時間のミリ秒）。 */
    @Volatile private var playUntil = 0L
    private val track: AudioTrack
    private var boost: LoudnessEnhancer? = null
    private val writer: Thread
    /** 片付けを頼まれたか。書き込みのスレッドが残っていれば、そのスレッドが抜けるときに片付ける。 */
    private val releasing = AtomicBoolean(false)
    private val freed = AtomicBoolean(false)

    init {
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if (callRoute) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBuf, sampleRate)) // 約0.5秒
            .build()
        // 既定では、溜め（約0.5秒）が満ちるまで鳴り始めない。訳の声は届いたらすぐ鳴らしたいので、約40ミリ秒で鳴り始める
        runCatching { track.setStartThresholdInFrames(START_FRAMES) }
            .onFailure { Log.w(TAG, "鳴り始めの量を変えられませんでした", it) }
        if (speed != 1f) {
            // 速さだけ変え、声の高さは変えない
            runCatching { track.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f) }
                .onFailure { Log.w(TAG, "速さを変えられませんでした", it) }
        }
        runCatching { boost = LoudnessEnhancer(track.audioSessionId) }
        try {
            track.play()
        } catch (e: Exception) {
            // 作れても鳴らせなければ、片付けてから知らせる
            runCatching { boost?.release() }
            runCatching { track.release() }
            throw e
        }
        writer = thread(name = "online-player", isDaemon = true) {
            try {
                while (running) {
                    val chunk = runCatching { queue.take() }.getOrNull() ?: break
                    if (!running || chunk.isEmpty()) break
                    applyVolume()
                    var off = 0
                    while (running && off < chunk.size) {
                        val n = track.write(chunk, off, chunk.size - off)
                        if (n <= 0) break
                        off += n
                    }
                }
            } finally {
                // 片付けを頼まれたあとに抜けたなら、ここで片付ける（release が待ちきれなかったとき）
                if (releasing.get()) free()
            }
        }
    }

    private fun applyVolume() {
        val (volume, gainMb) = AutoVolume.split(levelDb())
        runCatching { track.setVolume(volume) }
        runCatching {
            boost?.setTargetGain(gainMb)
            boost?.enabled = gainMb > 0
        }
    }

    /** 訳の声を足す（複数の接続のスレッドから呼ばれても、鳴り終わりの見込みが崩れないように1つずつ）。 */
    @Synchronized
    fun write(pcm: ByteArray) {
        if (!running || pcm.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        val ms = (pcm.size / 2.0 / sampleRate * 1000 / speed).toLong()
        playUntil = maxOf(playUntil, now) + ms
        queue.put(pcm)
    }

    /** いま訳の声が鳴っているか（騒音を測るときに除くため）。 */
    val speaking: Boolean get() = SystemClock.elapsedRealtime() < playUntil + 200

    fun release() {
        releasing.set(true)
        running = false
        queue.clear()
        queue.put(ByteArray(0))
        runCatching { track.pause(); track.flush() }
        runCatching { writer.join(500) }
        // まだ書き込みの途中で止まっていれば、止めて抜けさせてから片付ける（使っている最中に解放しない）
        if (writer.isAlive) {
            runCatching { track.stop() }
            runCatching { writer.join(1000) }
        }
        // まだ抜けなければ、使っている最中に解放しない。書き込みのスレッドが抜けるときに片付ける
        if (!writer.isAlive) free() else Log.w(TAG, "再生のスレッドが止まらないので、抜けたときに片付けます")
    }

    /** 効果と AudioTrack を1回だけ解放する。音を大きくする効果は、紐づく AudioTrack より先に解放する。 */
    private fun free() {
        if (!freed.compareAndSet(false, true)) return
        runCatching { boost?.release() }
        runCatching { track.release() }
    }

    companion object {
        private const val TAG = "OnlinePlayer"
        /** 鳴り始めに必要な量（24kHz で約40ミリ秒）。 */
        private const val START_FRAMES = 960
    }
}
