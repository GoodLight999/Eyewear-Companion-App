package io.github.goodlight999.eyewear

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.github.goodlight999.eyewear.service.CompanionService
import io.github.goodlight999.eyewear.ui.AssistActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** メガネのダブルタップ（音声コマンド）やアシスト操作の入口が、常駐サービスに正しく伝えるか。 */
@RunWith(RobolectricTestRunner::class)
class AssistActivityTest {
    private lateinit var app: Application

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppState.clear()
        AppState.setInputTest(false)
    }

    @After fun tearDown() = AppState.setInputTest(false)

    private fun launch(action: String?) =
        Robolectric.buildActivity(AssistActivity::class.java, Intent(action)).create().get()

    @Test fun voiceCommandFromTheGlassesStartsTheAgent() {
        val a = launch(Intent.ACTION_VOICE_COMMAND)
        assertTrue(a.isFinishing)
        val started = shadowOf(app).nextStartedService
        assertEquals(CompanionService.ACTION_AGENT, started.action)
        assertTrue(started.getBooleanExtra(CompanionService.EXTRA_FROM_HEADSET, false))
    }

    @Test fun assistGestureIsNotTreatedAsTheGlasses() {
        launch(Intent.ACTION_ASSIST)
        val started = shadowOf(app).nextStartedService
        assertEquals(CompanionService.ACTION_AGENT, started.action)
        assertFalse(started.getBooleanExtra(CompanionService.EXTRA_FROM_HEADSET, false))
    }

    @Test fun inputTestOnlyRecordsTheCall() {
        AppState.setInputTest(true)
        launch(Intent.ACTION_ASSIST)
        assertNull(shadowOf(app).nextStartedService)
        assertTrue(AppState.log.value.any { it.kind == "入力" })
    }

    @Test fun lockScreenSettingIsHonoured() {
        Settings(app).showWhenLocked = false
        val a = launch(Intent.ACTION_VOICE_COMMAND)
        assertFalse(shadowOf(a).showWhenLocked)
        Settings(app).showWhenLocked = true
        val b = launch(Intent.ACTION_VOICE_COMMAND)
        assertTrue(shadowOf(b).showWhenLocked)
    }

    @Test fun disabledAgentIgnoresGlassesAndAssistWithoutOpeningTheLockScreen() {
        Settings(app).agentEnabled = false
        val a = launch(Intent.ACTION_VOICE_COMMAND)
        assertFalse(shadowOf(a).showWhenLocked)
        launch(Intent.ACTION_ASSIST)
        CompanionService.send(app, CompanionService.ACTION_SEND_TEXT, "test")
        assertNull(shadowOf(app).nextStartedService)
        Settings(app).agentEnabled = true
        launch(Intent.ACTION_ASSIST)
        assertEquals(CompanionService.ACTION_AGENT, shadowOf(app).nextStartedService.action)
    }
}
