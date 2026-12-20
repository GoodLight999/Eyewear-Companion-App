package io.github.goodlight999.eyewear.core

import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 周りの騒音の大きさ（dBFS）を見積もる。話し声と、自分の読み上げが鳴っているあいだの音は数えない。
 * 直近 [window] フレーム（32ミリ秒ずつなら約5秒）の中央値を使うので、咳や物音ひとつでは跳ねない。
 */
class NoiseMeter(private val window: Int = 150) {
    private val levels = ArrayDeque<Float>()

    /** 1フレームを足す。[ignore] が true（話し声や読み上げ中）のフレームは捨てる。 */
    @Synchronized fun feed(frame: FloatArray, ignore: Boolean) {
        if (ignore || frame.isEmpty()) return
        var s = 0.0
        for (v in frame) s += v * v
        val rms = sqrt(s / frame.size)
        levels.addLast((20 * log10(rms.coerceAtLeast(1e-6))).toFloat())
        while (levels.size > window) levels.removeFirst()
    }

    /** 騒音の大きさ。まだ十分な量を聞いていなければ null。 */
    @get:Synchronized val levelDb: Float?
        get() = if (levels.size < 15) null else levels.sorted()[levels.size / 2]

    @Synchronized fun reset() = levels.clear()
}

/**
 * 騒音に合わせて読み上げを持ち上げる量。
 * 静か（[QUIET_DB] 以下）なら手動の音量のまま、うるさい（[LOUD_DB] 以上）ほど最大
 * [MAX_BOOST_DB] × 強さ まで直線的に上げる。静かになればまた下がる。
 */
object AutoVolume {
    const val QUIET_DB = -60f
    const val LOUD_DB = -30f
    const val MAX_BOOST_DB = 12f
    /** 手動の音量と自動の上乗せを足した、全体の上限（これ以上は音が割れやすい）。 */
    const val MAX_TOTAL_DB = 12f

    fun boostDb(noiseDb: Float?, strengthPercent: Int): Float {
        if (noiseDb == null) return 0f
        val t = ((noiseDb - QUIET_DB) / (LOUD_DB - QUIET_DB)).coerceIn(0f, 1f)
        return t * MAX_BOOST_DB * strengthPercent.coerceIn(0, 100) / 100f
    }

    /** 手動の音量（％）と自動の上乗せ（dB）から、全体の大きさ（dB、0 が端末のメディア音量のまま）。 */
    fun totalDb(manualPercent: Int, boostDb: Float): Float {
        val manual = if (manualPercent <= 0) -120f else (20 * log10(manualPercent / 100.0)).toFloat()
        return (manual + boostDb).coerceAtMost(MAX_TOTAL_DB)
    }

    /** dB を、読み上げ自体の音量（0〜1）と、それを超えて持ち上げる量（ミリベル）に分ける。 */
    fun split(totalDb: Float): Pair<Float, Int> =
        if (totalDb <= 0f) 10.0.pow(totalDb / 20.0).toFloat() to 0
        else 1f to (totalDb * 100).toInt()
}
