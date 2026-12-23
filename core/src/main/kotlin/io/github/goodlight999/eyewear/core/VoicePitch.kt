package io.github.goodlight999.eyewear.core

import kotlin.math.sqrt

enum class VoiceGender { FEMALE, MALE }

/**
 * 話し声の高さ（基本周波数）を YIN 法で見積もる。
 * 長い区間でも先頭の [MAX_VOICED_FRAMES] 個の有声フレームだけを見る（電池と時間のため）。
 */
object VoicePitch {
    private const val FRAME_MS = 40
    private const val HOP_MS = 20
    private const val MIN_HZ = 60
    private const val MAX_HZ = 400
    private const val THRESHOLD = 0.15f
    /** 声の男女の判定（[GenderModel]）に使うときの、周期とみなす緩めの基準（学ばせたときと同じ）。 */
    const val GENDER_THRESHOLD = 0.30f
    /** 男女の判定に使うときに見る有声フレームの最大数（20ミリ秒ごとなので6秒ぶん）。 */
    const val GENDER_MAX_VOICED_FRAMES = 300
    const val MAX_VOICED_FRAMES = 150
    private const val MIN_VOICED_FRAMES = 5

    /** 有声フレームの基本周波数の中央値（Hz）。声が少なすぎて決められなければ null。 */
    fun medianHz(samples: FloatArray, rate: Int = 16_000): Float? =
        median(voicedHz(samples, rate, THRESHOLD, MAX_VOICED_FRAMES), averageMiddle = false)

    /** 男女の判定（[GenderModel]）に使う声の高さ。周期の基準を緩め、偶数個なら真ん中2つの平均をとる（学ばせたときと同じ）。 */
    fun genderHz(samples: FloatArray, rate: Int = 16_000): Float? =
        median(voicedHz(samples, rate, GENDER_THRESHOLD, GENDER_MAX_VOICED_FRAMES), averageMiddle = true)

    private fun median(found: ArrayList<Float>?, averageMiddle: Boolean): Float? {
        if (found == null || found.size < MIN_VOICED_FRAMES) return null
        found.sort()
        val n = found.size
        return if (averageMiddle && n % 2 == 0) (found[n / 2 - 1] + found[n / 2]) / 2 else found[n / 2]
    }

    private fun voicedHz(samples: FloatArray, rate: Int, threshold: Float, maxVoiced: Int): ArrayList<Float>? {
        val frame = rate * FRAME_MS / 1000
        val hop = rate * HOP_MS / 1000
        if (samples.size < frame) return null
        val tauMin = rate / MAX_HZ
        val tauMax = rate / MIN_HZ
        if (frame <= tauMax) return null
        // 区間全体でいちばん大きいフレームの 1/4 より静かなフレームは見ない（息や雑音）
        var peak = 0f
        var start = 0
        while (start + frame <= samples.size) { peak = maxOf(peak, rms(samples, start, frame)); start += hop }
        if (peak < 0.005f) return null
        val found = ArrayList<Float>()
        val diff = FloatArray(tauMax + 1)
        start = 0
        while (start + frame <= samples.size && found.size < maxVoiced) {
            if (rms(samples, start, frame) >= peak / 4) yin(samples, start, frame - tauMax, tauMin, tauMax, diff, threshold)?.let { found += rate / it }
            start += hop
        }
        return found
    }

    private fun rms(x: FloatArray, start: Int, n: Int): Float {
        var s = 0.0
        for (i in start until start + n) s += x[i] * x[i]
        return sqrt(s / n).toFloat()
    }

    /** 1フレームの周期（サンプル数、補間つき）。周期が見つからなければ null（無声音など）。 */
    private fun yin(x: FloatArray, start: Int, w: Int, tauMin: Int, tauMax: Int, d: FloatArray, threshold: Float): Float? {
        for (tau in 1..tauMax) {
            var s = 0f
            for (j in 0 until w) { val v = x[start + j] - x[start + j + tau]; s += v * v }
            d[tau] = s
        }
        // 累積平均で正規化
        d[0] = 1f
        var running = 0f
        for (tau in 1..tauMax) {
            running += d[tau]
            d[tau] = if (running == 0f) 1f else d[tau] * tau / running
        }
        var tau = tauMin
        while (tau <= tauMax) {
            if (d[tau] < threshold) {
                while (tau + 1 <= tauMax && d[tau + 1] < d[tau]) tau++
                val prev = d[maxOf(tau - 1, 1)]
                val next = d[minOf(tau + 1, tauMax)]
                val denom = prev + next - 2 * d[tau]
                val shift = if (denom != 0f) (prev - next) / (2 * denom) else 0f
                return tau + shift.coerceIn(-1f, 1f)
            }
            tau++
        }
        return null
    }
}

/**
 * 声の高さから、読み上げに使う声（女性・男性）を決める。
 * はっきり低い（[MALE_BELOW] Hz 以下）か高い（[FEMALE_ABOVE] Hz 以上）ときだけ切り替え、
 * あいだの高さや決められない区間では直前の判断を続ける（同じ人が話し続けるとき声が揺れないように）。
 */
class SpeakerVoiceGuess {
    var current: VoiceGender? = null
        private set

    fun update(hz: Float?): VoiceGender? {
        when {
            hz == null -> {}
            hz <= MALE_BELOW -> current = VoiceGender.MALE
            hz >= FEMALE_ABOVE -> current = VoiceGender.FEMALE
        }
        return current
    }

    /**
     * [GenderModel] の女性らしさ（0〜1）で決める。[MALE_PROB_BELOW] 未満なら男性、[FEMALE_PROB_FROM] 以上なら女性、
     * あいだは自信がないので直前の判断を続ける（公開データで会話を真似て試すと、0.3〜0.7 を続ける形が一番よく当たったが、0.4〜0.6 などとの差は0.1ポイントほどで偶然の範囲）。
     */
    fun updateProbability(p: Float?): VoiceGender? {
        when {
            p == null -> {}
            p < MALE_PROB_BELOW -> current = VoiceGender.MALE
            p >= FEMALE_PROB_FROM -> current = VoiceGender.FEMALE
        }
        return current
    }

    fun reset() { current = null }

    companion object {
        const val MALE_BELOW = 155f
        const val FEMALE_ABOVE = 170f
        const val MALE_PROB_BELOW = 0.3f
        const val FEMALE_PROB_FROM = 0.7f
    }
}
