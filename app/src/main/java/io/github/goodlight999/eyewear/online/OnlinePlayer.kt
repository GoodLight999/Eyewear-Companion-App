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
import io.github.goodlight999.eyewear.core.online.SpeedSetter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.concurrent.thread

/**
 * オンラインの翻訳から届いた訳の声（24kHz の PCM）を流す。
 * 翻訳中はマイクと同じ通話の経路に流す（エコーキャンセルが効く）。端末の読み上げと同じ音量の決め方（手動の音量＋騒音での上乗せ）を使う。
 * ふだんは [speed] で流し、訳の声が溜まったら [maxSpeed] に一気に切り替えて追いつく（声の高さは変えない。[CatchUpSpeed]）。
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
    private var speedLogged = false
    /** AudioTrack に速さを伝える。受け付けなかった速さより上は求めず、下げるほうは何度でも試す。 */
    private val setter = SpeedSetter(1f) { s ->
        runCatching { track.playbackParams = PlaybackParams().setSpeed(s).setPitch(1f) }
            .onFailure { if (!speedLogged) { speedLogged = true; Log.w(TAG, "${s}倍の速さを受け付けませんでした", it) } }
            .isSuccess
    }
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
        runCatching { boost = LoudnessEnhancer(track.audioSessionId) }
        try {
            track.play()
        } catch (e: Exception) {
            // 作れても鳴らせなければ、片付けてから知らせる
            runCatching { boost?.release() }
            runCatching { track.release() }
            throw e
        }
        // 速さは鳴らし始めてから伝える（止まっているあいだの速さを受け付けない端末があっても、上限にしてしまわない）
        applySpeed()
        writer = thread(name = "online-player", isDaemon = true) {
            try {
                while (running) {
                    val chunk = runCatching { queue.take() }.getOrNull() ?: break
                    if (!running || chunk.isEmpty()) break
                    // 前の訳が鳴り終わってから届いた訳は、ふだんの速さから鳴らす（速いまま始めない）
                    if (inTrackFrames() <= IDLE_FRAMES || SystemClock.elapsedRealtime() >= playUntil) catchUp.reset()
                    applyVolume()
                    var off = 0
                    while (running && off < chunk.size) {
                        // 約0.1秒ずつ渡し、そのたびに溜まり具合で速さ（ふだんか最大の2段）を決め直す
                        catchUp.update(backlogSec())
                        applySpeed()
                        val n = track.write(chunk, off, minOf(chunk.size - off, BLOCK_BYTES))
                        if (n <= 0) break
                        off += n
                        framesWritten += n / 2
                        queuedBytes.addAndGet(-n.toLong())
                        playUntil = SystemClock.elapsedRealtime() + (backlogSec() * 1000 / setter.applied).toLong()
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

    /**
     * AudioTrack に渡したが、まだ鳴っていない音（フレーム）。再生位置は32ビットで一周するので、差は符号つき32ビットで取り、
     * 再生位置が書いた量を少し追い越して見えても負にせず0にする。AudioTrack の溜めより大きくはならない。
     */
    private fun inTrackFrames(): Long {
        val played = runCatching { track.playbackHeadPosition }.getOrNull() ?: return 0
        val diff = (framesWritten.toInt() - played).coerceAtLeast(0).toLong()
        val cap = runCatching { track.bufferSizeInFrames.toLong() }.getOrDefault(diff)
        return minOf(diff, cap)
    }

    /** 溜まっている音（等倍の秒）。まだ渡していない音（手元の残りを含む）と、渡したがまだ鳴っていない音。 */
    private fun backlogSec(): Double =
        (inTrackFrames() + queuedBytes.get().coerceAtLeast(0) / 2).toDouble() / sampleRate

    /** 決めた速さを AudioTrack にすぐ伝える（声の高さは変えない。速さは2段だけなので、切り替えたときだけ伝わる）。 */
    private fun applySpeed() {
        setter.request(catchUp.rate, SystemClock.elapsedRealtime(), exact = true)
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
        // write と同じ鍵で止める（止めたあとに溜まりの数が増えないように）
        synchronized(this) {
            releasing.set(true)
            running = false
            queue.clear()
            queuedBytes.set(0)
            queue.put(ByteArray(0))
        }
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
        /** これより少ない未再生の音は、鳴り終わったとみなす（24kHz で約50ミリ秒）。 */
        private const val IDLE_FRAMES = 1_200L
    }
}
