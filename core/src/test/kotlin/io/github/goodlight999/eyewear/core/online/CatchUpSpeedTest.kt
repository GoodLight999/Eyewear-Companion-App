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
}
