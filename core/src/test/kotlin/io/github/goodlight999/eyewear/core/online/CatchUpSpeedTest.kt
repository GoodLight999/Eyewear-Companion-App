package io.github.goodlight999.eyewear.core.online

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CatchUpSpeedTest {
    private fun CatchUpSpeed.run(backlogSec: Double, seconds: Double): Float {
        repeat((seconds / 0.1).toInt()) { update(backlogSec, 0.1) }
        return rate
    }

    @Test
    fun aSmallBacklogKeepsTheUsualSpeed() {
        val c = CatchUpSpeed(1.2f, 2.5f)
        assertEquals(1.2f, c.run(0.9, 10.0))
    }

    @Test
    fun aLargeBacklogRisesToTheMaximumButNoFurther() {
        val c = CatchUpSpeed(1.2f, 2.5f)
        assertEquals(2.5f, c.run(20.0, 10.0), 1e-4f)
    }

    @Test
    fun theSpeedChangesGradually() {
        val c = CatchUpSpeed(1.2f, 2.5f)
        c.update(20.0, 1.0)
        assertEquals(1.7f, c.rate, 1e-4f)
        // 一度に長い時間がたっても、1秒ぶんまでしか変えない
        c.update(20.0, 30.0)
        assertEquals(2.2f, c.rate, 1e-4f)
    }

    @Test
    fun theSpeedFollowsTheBacklogInBetween() {
        // 溜まり3秒なら 1.2 + 0.5 × (3 − 1) = 2.2倍
        val c = CatchUpSpeed(1.2f, 2.5f)
        assertEquals(2.2f, c.run(3.0, 10.0), 1e-4f)
    }

    @Test
    fun itReturnsToTheUsualSpeedWhenCaughtUp() {
        val c = CatchUpSpeed(1.2f, 2.5f)
        c.run(20.0, 10.0)
        assertEquals(1.2f, c.run(0.0, 10.0), 1e-4f)
    }

    @Test
    fun aMaximumAtOrBelowTheUsualSpeedTurnsCatchingUpOff() {
        val c = CatchUpSpeed(1.5f, 1.2f)
        assertEquals(1.5f, c.max)
        assertEquals(1.5f, c.run(30.0, 10.0))
        assertTrue(CatchUpSpeed(1.0f, 1.0f).run(30.0, 10.0) == 1.0f)
    }

    @Test
    fun resetGoesBackToTheUsualSpeedAtOnce() {
        val c = CatchUpSpeed(1.2f, 2.5f)
        c.run(20.0, 10.0)
        c.reset()
        assertEquals(1.2f, c.rate)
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
        s.request(1.2f, 300, exact = true)
        assertEquals(1.2f, s.applied)
    }
}
