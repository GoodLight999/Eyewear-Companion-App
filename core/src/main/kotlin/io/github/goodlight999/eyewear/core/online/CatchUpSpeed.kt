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

    companion object {
        /** これより多く溜まったら速め始める（等倍の秒）。 */
        const val START_SEC = 1.0
        /** 溜まりが1秒増えるごとに上げる速さ（倍）。 */
        const val GAIN_PER_SEC = 0.5
        /** 1秒あたりに変える速さの上限（倍）。1.2倍から2.5倍まで約2.6秒。 */
        const val SLEW_PER_SEC = 0.5
    }
}
