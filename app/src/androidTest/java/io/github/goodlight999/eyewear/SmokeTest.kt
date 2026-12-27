package io.github.goodlight999.eyewear

import android.Manifest
import android.content.Intent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.github.goodlight999.eyewear.service.CompanionService
import io.github.goodlight999.eyewear.ui.AssistActivity
import io.github.goodlight999.eyewear.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * エミュレータで、画面・音声コマンドの入口・常駐サービスを実際に動かす。
 * メガネはつながっていないので、モデルがない・メガネがないという知らせで止まるのが正しい動き。
 */
@RunWith(AndroidJUnit4::class)
class SmokeTest {
    @get:Rule val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.POST_NOTIFICATIONS,
        Manifest.permission.BLUETOOTH_CONNECT,
    )

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @After fun quit() {
        CompanionService.send(context, CompanionService.ACTION_QUIT)
        Thread.sleep(500)
    }

    private fun waitForLog(timeoutMs: Long, cond: (LogLine) -> Boolean): LogLine? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            AppState.log.value.firstOrNull(cond)?.let { return it }
            Thread.sleep(100)
        }
        return null
    }

    private fun dumpLog() = AppState.log.value.joinToString("\n") { "${it.kind}: ${it.text}" }

    @Test fun mainScreenShowsAndTheAgentButtonReportsMissingModels() {
        compose.onNodeWithText("Eyewear Companion").assertExists()
        AppState.clear()
        compose.onNode(hasTestTag("page-HOME")).performScrollToNode(hasText("エージェントに話す"))
        compose.onNodeWithText("エージェントに話す").performScrollTo().assertIsDisplayed().performClick()
        val line = waitForLog(15_000) { it.kind == "失敗" || it.kind == "起動失敗" || it.kind == "切替" }
        assertNotNull("知らせが出ません:\n${dumpLog()}", line)
        assertFalse(dumpLog(), AppState.log.value.any { it.kind == "起動失敗" })
    }

    @Test fun voiceCommandFromTheBackgroundStartsTheServiceWithTheMic() {
        AppState.clear()
        // 画面を閉じてから、メガネの音声コマンドと同じ入口を叩く
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        context.startActivity(
            Intent(Intent.ACTION_VOICE_COMMAND).setClass(context, AssistActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        val line = waitForLog(15_000) { it.kind == "失敗" || it.kind == "起動失敗" || it.kind == "切替" || it.kind == "マイク" }
        assertNotNull("知らせが出ません:\n${dumpLog()}", line)
        assertFalse("常駐を始められませんでした:\n${dumpLog()}", AppState.log.value.any { it.kind == "起動失敗" })
        assertNotNull(CompanionService.running)
    }

    @Test fun translationButtonReportsMissingModels() {
        AppState.clear()
        compose.onNodeWithText("翻訳を始める").performScrollTo().assertIsDisplayed().performClick()
        val line = waitForLog(15_000) { it.text.contains("まだ端末にありません") }
        assertNotNull("知らせが出ません:\n${dumpLog()}", line)
    }
}
