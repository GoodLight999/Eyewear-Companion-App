package io.github.goodlight999.eyewear.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EnergyGateSilenceTest {
    @Test
    fun staysClosedPastSignedSampleLimitAndStillRespondsToSpeech() {
        val gate = EnergyGate()
        val silence = FloatArray(512)
        // 16 kHz で約37時間分。旧実装では 4,194,305 フレーム目で再び開いた。
        repeat(Int.MAX_VALUE / silence.size + 2) {
            if (gate.accept(silence)) error("無音でゲートが開いた（${it + 1}フレーム目）")
        }
        assertTrue(gate.accept(FloatArray(512) { 0.2f }))
        // 600 ms = 9,600 サンプル。18フレームの後も開き、19フレーム目で閉じる。
        repeat(18) { assertTrue(gate.accept(silence)) }
        assertFalse(gate.accept(silence))
    }
}
