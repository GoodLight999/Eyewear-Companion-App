package io.github.goodlight999.eyewear.util

import android.os.SystemClock
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.core.AutoVolume
import io.github.goodlight999.eyewear.core.NoiseMeter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 読み上げの大きさを、手動の音量と周りの騒音から決める。騒音は翻訳中のマイクの音から測る。 */
object Loudness {
    private val meter = NoiseMeter()
    @Volatile private var heardAt = 0L

    /** 画面に出す「周りの音」と「自動で足した量」。測っていなければ null。 */
    data class Reading(val noiseDb: Float, val boostDb: Float)
    private val _reading = MutableStateFlow<Reading?>(null)
    val reading: StateFlow<Reading?> = _reading

    /** マイクの1フレームを渡す。話し声や自分の読み上げが鳴っているあいだは [ignore] を true に。 */
    fun hear(frame: FloatArray, ignore: Boolean) {
        meter.feed(frame, ignore)
        if (!ignore) heardAt = SystemClock.elapsedRealtime()
    }

    fun reset() { meter.reset(); heardAt = 0L; _reading.value = null }

    /** 30秒より前の騒音は当てにしない（場所が変わっているかもしれない）。 */
    private fun noiseNow(): Float? =
        if (SystemClock.elapsedRealtime() - heardAt > 30_000) null else meter.levelDb

    /** 読み上げ全体の大きさ（dB）。0 で端末のメディア音量のまま。 */
    fun speechDb(settings: Settings): Float {
        val noise = noiseNow()
        val boost = if (settings.autoVolume) AutoVolume.boostDb(noise, settings.autoVolumeStrength) else 0f
        _reading.value = noise?.let { Reading(it, boost) }
        return AutoVolume.totalDb(settings.speechVolume, boost)
    }
}
