package io.github.goodlight999.eyewear.core.online

/**
 * 訳の声が溜まったら、捨てずに読み上げを速めて追いつく。
 *
 * 溜まっている音（等倍の秒）が [startSec] を超えた分に比例して、ふだんの速さ [base] から最大の速さ [max] まで上げる
 * （ExoPlayer のライブ再生の追いつきや、同時通訳アプリ sokuji の追いつきと同じ、溜まり具合に比例する決め方）。
 * 速さは1秒あたり [slewPerSec] までしか変えない（届くたびに速さが跳ねないように）。
 * [max] が [base] 以下なら追いつかない（いつも [base]）。
 */
class CatchUpSpeed(
    val base: Float,
    max: Float,
    private val startSec: Double = START_SEC,
    private val gainPerSec: Double = GAIN_PER_SEC,
    private val slewPerSec: Double = SLEW_PER_SEC,
) {
    val max: Float = maxOf(base, max)

    /** いまの速さ。 */
    var rate: Float = base
        private set

    /** 溜まっている音 [backlogSec]（等倍の秒）と、前に呼んでからの時間 [dtSec] から、次の速さを決める。 */
    fun update(backlogSec: Double, dtSec: Double): Float {
        val target = (base + gainPerSec * (backlogSec - startSec)).coerceIn(base.toDouble(), max.toDouble())
        val step = slewPerSec * dtSec.coerceIn(0.0, 1.0)
        rate = (rate + (target - rate).coerceIn(-step, step)).toFloat().coerceIn(base, this.max)
        return rate
    }

    /** ふだんの速さに戻す（前の音が鳴り終わって、黙っていたあとに次の訳が届いたとき）。 */
    fun reset() { rate = base }

    companion object {
        /** これより多く溜まったら速め始める（等倍の秒）。 */
        const val START_SEC = 1.0
        /** 溜まりが1秒増えるごとに上げる速さ（倍）。 */
        const val GAIN_PER_SEC = 0.5
        /** 1秒あたりに変える速さの上限（倍）。1.2倍から2.5倍まで約2.6秒。 */
        const val SLEW_PER_SEC = 0.5
    }
}

/**
 * 決めた速さを再生側（AudioTrack など）に伝える。少しの違いや短い間隔では伝えない（伝えるたびに音が乱れないように）。
 * 受け付けなかった速さより上は、それ以降求めない。下げるほうは、受け付けなくても次の間隔でまた試す（速いまま戻れなくならないように）。
 */
class SpeedSetter(
    initial: Float = 1f,
    private val minStep: Float = MIN_STEP,
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
    private val set: (Float) -> Boolean,
) {
    /** いま再生側に設定されている速さ。 */
    var applied: Float = initial
        private set

    /** 再生側が受け付けた最も速い速さ（それより上を受け付けなかったとき）。 */
    var cap: Float = Float.MAX_VALUE
        private set

    private var lastAt: Long? = null

    /** 速さ [s] を求める。[exact] なら、少しの違いでも間隔が短くても伝える（ふだんの速さや最大の速さに着いたとき）。 */
    fun request(s: Float, nowMs: Long, exact: Boolean = false) {
        val t = minOf(s, cap)
        val diff = kotlin.math.abs(t - applied)
        if (diff < 1e-4f) return
        val last = lastAt
        if (!exact && (diff < minStep || (last != null && nowMs - last < minIntervalMs))) return
        if (set(t)) {
            applied = t
        } else if (t > applied) {
            cap = applied
        }
        lastAt = nowMs
    }

    companion object {
        /** これより小さな速さの違いでは伝えない。 */
        const val MIN_STEP = 0.05f
        /** 伝える間隔の下限（ミリ秒）。 */
        const val MIN_INTERVAL_MS = 250L
    }
}
