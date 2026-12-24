package io.github.goodlight999.eyewear.online

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.media.audiofx.LoudnessEnhancer
import android.os.SystemClock
import android.util.Log
import io.github.goodlight999.eyewear.core.AutoVolume
import io.github.goodlight999.eyewear.core.online.CatchUpSpeed
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.concurrent.thread

/**
 * オンラインの翻訳から届いた訳の声（24kHz の PCM）を流す。
 * 翻訳中はマイクと同じ通話の経路に流す（エコーキャンセルが効く）。端末の読み上げと同じ音量の決め方（手動の音量＋騒音での上乗せ）を使う。
 * ふだんは [speed] で流し、訳の声が溜まったら [maxSpeed] まで速めて追いつく（声の高さは変えない。[CatchUpSpeed]）。
 */
class OnlinePlayer(
    callRoute: Boolean,
    speed: Float,
    maxSpeed: Float,
    private val levelDb: () -> Float,
    private val sampleRate: Int = 24_000,
) {
    private val queue = LinkedBlockingQueue<ByteArray>()
    /** 届いたがまだ AudioTrack に渡していない音（バイト）。 */
    private val queuedBytes = AtomicLong(0)
    private val catchUp = CatchUpSpeed(speed, maxSpeed)
    /** AudioTrack に設定した速さ。 */
    @Volatile private var applied = 1f
    private var speedFailed = false
    /** AudioTrack に渡した音（フレーム）。書き込みのスレッドだけが使う。 */
    private var framesWritten = 0L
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
            // 約0.5秒。速めるときは、速さ×最小の大きさより大きくないと AudioTrack が速さを受け付けない
            .setBufferSizeInBytes(maxOf(minBuf * (ceil(catchUp.max.toDouble()).toInt() + 1), sampleRate))
            .build()
        // 既定では、溜め（約0.5秒）が満ちるまで鳴り始めない。訳の声は届いたらすぐ鳴らしたいので、約40ミリ秒で鳴り始める
        runCatching { track.setStartThresholdInFrames(START_FRAMES) }
            .onFailure { Log.w(TAG, "鳴り始めの量を変えられませんでした", it) }
        applySpeed(catchUp.rate)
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
                var last = SystemClock.elapsedRealtime()
                while (running) {
                    val chunk = runCatching { queue.take() }.getOrNull() ?: break
                    if (!running || chunk.isEmpty()) break
                    applyVolume()
                    var off = 0
                    while (running && off < chunk.size) {
                        // 約0.1秒ずつ渡し、そのたびに溜まり具合で速さを決め直す
                        val now = SystemClock.elapsedRealtime()
                        applySpeed(catchUp.update(backlogSec(), (now - last) / 1000.0))
                        last = now
                        val n = track.write(chunk, off, minOf(chunk.size - off, BLOCK_BYTES))
                        if (n <= 0) break
                        off += n
                        framesWritten += n / 2
                        queuedBytes.addAndGet(-n.toLong())
                        playUntil = SystemClock.elapsedRealtime() + (backlogSec() * 1000 / applied).toLong()
                    }
                    // 書けなかった残りは捨てたので、溜まりの数からも外す
                    if (off < chunk.size) queuedBytes.addAndGet(-(chunk.size - off).toLong())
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

    /** 溜まっている音（等倍の秒）。まだ渡していない音（手元の残りを含む）と、渡したがまだ鳴っていない音。 */
    private fun backlogSec(): Double {
        val played = runCatching { track.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(framesWritten)
        val inTrack = (framesWritten - played).coerceAtLeast(0)
        return (inTrack + queuedBytes.get().coerceAtLeast(0) / 2).toDouble() / sampleRate
    }

    /** 速さを変える（声の高さは変えない）。少しの違いでは変えない。AudioTrack が受け付けなければ、そのときの速さのまま。 */
    private fun applySpeed(s: Float) {
        if (speedFailed || abs(s - applied) < SPEED_STEP) return
        runCatching { track.playbackParams = PlaybackParams().setSpeed(s).setPitch(1f) }
            .onSuccess { applied = s }
            .onFailure { speedFailed = true; Log.w(TAG, "速さを変えられませんでした（${applied}倍のまま流します）", it) }
    }

    /** 訳の声を足す（複数の接続のスレッドから呼ばれても1つずつ）。 */
    @Synchronized
    fun write(pcm: ByteArray) {
        if (!running || pcm.isEmpty()) return
        queuedBytes.addAndGet(pcm.size.toLong())
        queue.put(pcm)
    }

    /** いま訳の声が鳴っているか（騒音を測るときに除くため）。 */
    val speaking: Boolean get() = queuedBytes.get() > 0 || SystemClock.elapsedRealtime() < playUntil + 200

    fun release() {
        releasing.set(true)
        running = false
        queue.clear()
        queuedBytes.set(0)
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
        /** 一度に渡す音の上限（24kHz で約0.1秒）。そのたびに速さを決め直す。 */
        private const val BLOCK_BYTES = 4_800
        /** これより小さな速さの違いでは、AudioTrack の速さを変えない。 */
        private const val SPEED_STEP = 0.02f
    }
}
