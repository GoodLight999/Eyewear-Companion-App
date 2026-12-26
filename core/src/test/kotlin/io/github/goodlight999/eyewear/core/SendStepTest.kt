package io.github.goodlight999.eyewear.core

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SendStepTest {
    /** 時計を進めるだけの待ちで動かし、結果を同期で受け取る */
    private fun run(sends: List<Boolean?>, enter: Boolean?): Triple<Boolean, Int, Int> {
        var clock = 0L
        var pressed = 0
        var entered = 0
        var result: Result<Boolean>? = null
        suspend {
            sendByButtonOrEnter(
                pressSend = { sends.getOrElse(pressed++) { sends.last() } },
                pressEnter = { entered++; enter },
                now = { clock },
                pause = { clock += it },
            )
        }.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
        return Triple(result!!.getOrThrow(), pressed, entered)
    }

    @Test
    fun aRefusedClickIsRetriedInsteadOfEndingTheWait() {
        val (sent, pressed, entered) = run(listOf(false, false, true), enter = true)
        assertTrue(sent)
        assertEquals(3, pressed)
        assertEquals(0, entered)
    }

    @Test
    fun clicksThatNeverTakeFallBackToTheKeyboardOnce() {
        val (sent, pressed, entered) = run(listOf(false), enter = true)
        assertTrue(sent)
        assertEquals(12, pressed) // 3秒を0.25秒ごと
        assertEquals(1, entered)
    }

    @Test
    fun noButtonAndNoKeyboardSendIsNotSent() {
        assertFalse(run(listOf(null), enter = null).first)
        assertFalse(run(listOf(false), enter = false).first)
    }

    @Test
    fun aButtonThatAppearsLaterIsPressed() {
        val (sent, pressed, entered) = run(listOf(null, null, null, true), enter = false)
        assertTrue(sent)
        assertEquals(4, pressed)
        assertEquals(0, entered)
    }
}
