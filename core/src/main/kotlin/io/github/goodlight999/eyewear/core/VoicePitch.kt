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
    const val MAX_VOICED_FRAMES = 150
    private const val MIN_VOICED_FRAMES = 5

    /** 有声フレームの基本周波数の中央値（Hz）。声が少なすぎて決められなければ null。 */
    fun medianHz(samples: FloatArray, rate: Int = 16_000): Float? {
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
        while (start + frame <= samples.size && found.size < MAX_VOICED_FRAMES) {
            if (rms(samples, start, frame) >= peak / 4) yin(samples, start, frame - tauMax, tauMin, tauMax, diff)?.let { found += rate / it }
            start += hop
        }
        if (found.size < MIN_VOICED_FRAMES) return null
        found.sort()
        return found[found.size / 2]
    }

    private fun rms(x: FloatArray, start: Int, n: Int): Float {
        var s = 0.0
        for (i in start until start + n) s += x[i] * x[i]
        return sqrt(s / n).toFloat()
    }

    /** 1フレームの周期（サンプル数、補間つき）。周期が見つからなければ null（無声音など）。 */
    private fun yin(x: FloatArray, start: Int, w: Int, tauMin: Int, tauMax: Int, d: FloatArray): Float? {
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
            if (d[tau] < THRESHOLD) {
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

    fun reset() { current = null }

    companion object {
        const val MALE_BELOW = 155f
        const val FEMALE_ABOVE = 170f
    }
}
