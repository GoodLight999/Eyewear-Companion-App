package io.github.goodlight999.eyewear.core

import kotlin.math.sqrt

/**
 * 無音のあいだは VAD も動かさないための安い音量ゲート。
 * 周囲の雑音レベルをゆっくり追いかけ、それより十分大きい音が来たら開く。
 * 開いたあとは hangMs のあいだ開いたままにして、語頭・語尾の取りこぼしを防ぐ。
 */
class EnergyGate(
    private val sampleRate: Int = 16000,
    private val ratio: Float = 2.5f,
    private val floorRms: Float = 0.004f,
    private val hangMs: Int = 600,
) {
    private var noise = floorRms
    private var hangSamples = 0

    fun rms(frame: FloatArray): Float {
        var acc = 0.0
        for (v in frame) acc += v * v
        return sqrt(acc / frame.size.coerceAtLeast(1)).toFloat()
    }

    /** true なら後段（VAD）に渡す。 */
    fun accept(frame: FloatArray): Boolean {
        val r = rms(frame)
        val loud = r > maxOf(noise * ratio, floorRms)
        if (loud) {
            hangSamples = sampleRate * hangMs / 1000
        } else {
            // 静かなときだけ雑音レベルを更新（ゆっくり）
            noise = 0.95f * noise + 0.05f * r.coerceAtLeast(floorRms / 2)
            // 無音が約37時間続いても、負数の桁あふれでゲートを開かない。
            hangSamples = (hangSamples - frame.size).coerceAtLeast(0)
        }
        return loud || hangSamples > 0
    }

    fun reset() { noise = floorRms; hangSamples = 0 }
}
