package io.github.goodlight999.eyewear.core.online

/**
 * 訳の声が溜まったら、捨てずに読み上げを速めて追いつく。
 *
 * 速さは2段だけで、なめらかには変えない（途中の速さを通らない）。溜まっている音（等倍の秒）が [onSec] を超えたら
 * 最大の速さ [max] に一気に上げ、[offSec] を下回ったら、ふだんの速さ [base] に一気に戻す。上げる溜まりと戻す溜まりを
 * 分けて、行ったり来たりしないようにする。[max] が [base] 以下なら追いつかない（いつも [base]）。
 */
class CatchUpSpeed(
    val base: Float,
    max: Float,
    private val onSec: Double = ON_SEC,
    private val offSec: Double = OFF_SEC,
) {
    val max: Float = maxOf(base, max)

    /** いまの速さ（[base] か [max]）。 */
    var rate: Float = base
        private set

    /** 溜まっている音 [backlogSec]（等倍の秒）から、次の速さを決める。 */
    fun update(backlogSec: Double): Float {
        if (max <= base) return base
        rate = when {
            rate == base && backlogSec > onSec -> max
            rate == max && backlogSec < offSec -> base
            else -> rate
        }
        return rate
    }

    /** ふだんの速さに戻す（前の音が鳴り終わって、黙っていたあとに次の訳が届いたとき）。 */
    fun reset() { rate = base }

    companion object {
        /** これより多く溜まったら、最大の速さに上げる（等倍の秒）。 */
        const val ON_SEC = 2.0
        /** これより少なくなったら、ふだんの速さに戻す（等倍の秒）。 */
        const val OFF_SEC = 0.3
    }
}

/**
 * 決めた速さを再生側（AudioTrack など）に伝える。少しの違いや短い間隔では伝えない（伝えるたびに音が乱れないように）。
 * 受け付けなかった速さより上は、それ以降求めない。下げるほうは、受け付けなくても [retryMs] たったらまた試す（速いまま戻れなくならないように）。
 */
class SpeedSetter(
    initial: Float = 1f,
    private val minStep: Float = MIN_STEP,
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
    private val retryMs: Long = RETRY_MS,
    private val set: (Float) -> Boolean,
) {
    /** いま再生側に設定されている速さ。 */
    var applied: Float = initial
        private set

    /** 再生側が受け付けた最も速い速さ（それより上を受け付けなかったとき）。 */
    var cap: Float = Float.MAX_VALUE
        private set

    private var lastAt: Long? = null
    private var failedTarget: Float? = null
    private var failedAt = 0L

    /** 速さ [s] を求める。[exact] なら、少しの違いでも間隔が短くても伝える（ふだんの速さや最大の速さに着いたとき）。 */
    fun request(s: Float, nowMs: Long, exact: Boolean = false) {
        val t = minOf(s, cap)
        val diff = kotlin.math.abs(t - applied)
        if (diff < 1e-4f) return
        val last = lastAt
        if (!exact && (diff < minStep || (last != null && nowMs - last < minIntervalMs))) return
        // 受け付けなかったのと同じ速さは、[retryMs] たつまで試し直さない（[exact] でも）
        if (failedTarget == t && nowMs - failedAt < retryMs) return
        if (set(t)) {
            applied = t
            failedTarget = null
        } else {
            if (t > applied) cap = applied
            failedTarget = t
            failedAt = nowMs
        }
        lastAt = nowMs
    }

    companion object {
        /** これより小さな速さの違いでは伝えない。 */
        const val MIN_STEP = 0.05f
        /** 伝える間隔の下限（ミリ秒）。 */
        const val MIN_INTERVAL_MS = 250L
        /** 受け付けなかった速さを、また試すまでの間（ミリ秒）。 */
        const val RETRY_MS = 1_000L
    }
}
