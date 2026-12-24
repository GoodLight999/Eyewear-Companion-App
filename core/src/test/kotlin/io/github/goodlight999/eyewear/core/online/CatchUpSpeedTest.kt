package io.github.goodlight999.eyewear.core.online

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CatchUpSpeedTest {
    @Test
    fun itSwitchesStraightToTheMaximumAndBackWithNothingInBetween() {
        val c = CatchUpSpeed(1.2f, 2.5f)
        assertEquals(1.2f, c.update(1.9))
        assertEquals(2.5f, c.update(2.1))
        // 溜まりが減っても、戻す溜まりまでは最大のまま（途中の速さは使わない）
        assertEquals(2.5f, c.update(1.0))
        assertEquals(2.5f, c.update(0.31))
        assertEquals(1.2f, c.update(0.29))
        // 戻したあとも、上げる溜まりを超えるまではふだんの速さ
        assertEquals(1.2f, c.update(1.5))
    }

    @Test
    fun resetGoesBackToTheUsualSpeedAtOnce() {
        val c = CatchUpSpeed(1.2f, 2.5f)
        c.update(5.0)
        c.reset()
        assertEquals(1.2f, c.rate)
    }

    @Test
    fun aMaximumAtOrBelowTheUsualSpeedTurnsCatchingUpOff() {
        val c = CatchUpSpeed(1.5f, 1.2f)
        assertEquals(1.5f, c.max)
        assertEquals(1.5f, c.update(30.0))
        assertTrue(CatchUpSpeed(1.0f, 1.0f).update(30.0) == 1.0f)
    }

    @Test
    fun theSetterSkipsSmallAndFrequentChanges() {
        val sent = mutableListOf<Float>()
        val s = SpeedSetter(1.2f) { sent += it; true }
        s.request(1.23f, 0)
        assertTrue(sent.isEmpty())
        s.request(1.3f, 0)
        s.request(1.4f, 100)
        assertEquals(listOf(1.3f), sent)
        s.request(1.4f, 300)
        assertEquals(listOf(1.3f, 1.4f), sent)
        // ふだんの速さに着いたときは、少しの違いでもすぐ伝える
        s.request(1.38f, 310, exact = true)
        assertEquals(1.38f, s.applied)
    }

    @Test
    fun aRefusedSpeedCapsFasterRequestsButSlowingDownStillWorks() {
        // 2倍を超える速さを受け付けない再生側
        val s = SpeedSetter(1.2f) { it <= 2.0f }
        var t = 0L
        for (v in listOf(1.5f, 2.0f, 2.5f, 3.0f)) { s.request(v, t); t += 300 }
        assertEquals(2.0f, s.applied)
        assertEquals(2.0f, s.cap)
        // 溜まりがなくなれば、ふだんの速さに戻れる
        s.request(1.2f, t, exact = true)
        assertEquals(1.2f, s.applied)
        // 上限より上は求めない
        s.request(2.5f, t + 300)
        assertEquals(2.0f, s.applied)
    }

    @Test
    fun aRefusedSlowDownIsTriedAgainLater() {
        var refuse = true
        val s = SpeedSetter(2.0f) { !refuse }
        s.request(1.2f, 0, exact = true)
        assertEquals(2.0f, s.applied)
        refuse = false
        // 受け付けなかった速さは、1秒たつまで試し直さない
        s.request(1.2f, 300, exact = true)
        assertEquals(2.0f, s.applied)
        s.request(1.2f, 1_000, exact = true)
        assertEquals(1.2f, s.applied)
    }

    @Test
    fun aSpeedThatIsNeverAcceptedIsTriedAtMostOnceASecond() {
        var calls = 0
        val s = SpeedSetter(1.0f) { calls++; false }
        for (t in 0L until 5_000L step 100) s.request(0.8f, t, exact = true)
        assertEquals(5, calls)
        assertEquals(1.0f, s.applied)
    }
}
