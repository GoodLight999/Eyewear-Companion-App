package io.github.goodlight999.eyewear

import android.Manifest
import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.goodlight999.eyewear.service.CompanionService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

/** モデルがまだないときなど、翻訳とエージェントが失敗する道筋で、落ちずに知らせて元に戻るか。 */
@RunWith(RobolectricTestRunner::class)
class CompanionServiceTest {
    private lateinit var app: Application
    private var controller: ServiceController<CompanionService>? = null

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        AppState.clear()
        AppState.setMode(Mode.IDLE)
    }

    @After fun tearDown() {
        controller?.destroy()
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun start(action: String, configure: Intent.() -> Unit = {}): CompanionService {
        val i = Intent(app, CompanionService::class.java).setAction(action).apply(configure)
        val c = Robolectric.buildService(CompanionService::class.java, i).create().startCommand(0, 1)
        controller = c
        return c.get()
    }

    private fun waitFor(what: String, timeoutMs: Long = 15_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            idle()
            if (cond()) return
            Thread.sleep(20)
        }
        throw AssertionError("$what を待ちましたが来ません。記録: ${AppState.log.value.joinToString { "${it.kind}:${it.text}" }}")
    }

    private fun logged(text: String) = AppState.log.value.any { it.text.contains(text) }

    @Test fun translationWithoutModelsSaysSoAndReturnsToIdle() {
        start(CompanionService.ACTION_TRANSLATE_START)
        waitFor("モデルがないという知らせ") { logged("まだ端末にありません") }
        waitFor("待機に戻る") { AppState.mode.value == Mode.IDLE }
    }

    @Test fun onlineWithoutKeySaysSoAndFallsBackToTheDevice() {
        Settings(app).translateEngine = TranslateEngine.ONLINE_FREE
        start(CompanionService.ACTION_TRANSLATE_START)
        waitFor("キーがないという知らせ") { logged("Gemini の無料枠のキーが入っていません") }
        waitFor("端末の翻訳に切り替える知らせ") { logged("端末の翻訳に切り替えます") }
        waitFor("端末のモデルがないという知らせ") { logged("まだ端末にありません") }
        waitFor("待機に戻る") { AppState.mode.value == Mode.IDLE }
    }

    @Test fun onlineWithoutKeyStopsWhenFallbackIsOff() {
        Settings(app).apply { translateEngine = TranslateEngine.ONLINE_PAID; onlineFallback = false }
        start(CompanionService.ACTION_TRANSLATE_START)
        waitFor("キーがないという知らせ") { logged("Gemini の有料枠のキーが入っていません") }
        waitFor("待機に戻る") { AppState.mode.value == Mode.IDLE }
        assertFalse(logged("端末の翻訳に切り替えます"))
    }

    @Test fun agentFromTheGlassesWithoutModelsSaysSoAndReturnsToIdle() {
        start(CompanionService.ACTION_AGENT) { putExtra(CompanionService.EXTRA_FROM_HEADSET, true) }
        waitFor("音声検出のモデルがないという知らせ") { logged("Silero VAD がまだ端末にありません") }
        waitFor("待機に戻る") { AppState.mode.value == Mode.IDLE }
    }

    @Test fun typedRequestWithoutAnyRouteIsKeptInTheLog() {
        Settings(app).speakAgentReply = false
        start(CompanionService.ACTION_SEND_TEXT) { putExtra(CompanionService.EXTRA_TEXT, "クロード、テスト") }
        waitFor("受け渡しの記録") { AppState.log.value.any { it.kind == "受け渡し" } }
        waitFor("待機に戻る") { AppState.mode.value == Mode.IDLE }
    }

    @Test fun notificationFollowsTheStateAfterTranslationStops() {
        start(CompanionService.ACTION_TRANSLATE_START)
        controller!!.withIntent(Intent(app, CompanionService::class.java).setAction(CompanionService.ACTION_TRANSLATE_STOP)).startCommand(0, 2)
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        fun shown() = shadowOf(nm).allNotifications.lastOrNull()
        waitFor("通知が待機中になる") {
            val n = shown() ?: return@waitFor false
            n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString() == "待機中" &&
                n.actions?.any { it.title == "翻訳を始める" } == true
        }
    }

    @Test fun quitStopsEverything() {
        val svc = start(CompanionService.ACTION_TRANSLATE_START)
        assertTrue(svc != null)
        controller!!.withIntent(Intent(app, CompanionService::class.java).setAction(CompanionService.ACTION_QUIT)).startCommand(0, 2)
        waitFor("待機に戻る") { AppState.mode.value == Mode.IDLE }
        assertEquals(Mode.IDLE, AppState.mode.value)
    }

    @Test fun noNotificationIsLeftAfterQuit() {
        start(CompanionService.ACTION_TRANSLATE_START)
        val c = controller!!
        c.withIntent(Intent(app, CompanionService::class.java).setAction(CompanionService.ACTION_QUIT)).startCommand(0, 2)
        c.destroy()
        controller = null
        idle()
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        assertEquals("終了後に残った通知: ${shadowOf(nm).allNotifications.map { it.extras.getCharSequence(android.app.Notification.EXTRA_TEXT) }}",
            0, shadowOf(nm).allNotifications.size)
    }

    @Test fun disablingAgentRemovesOnlyItsNotificationActionAndRejectsOldIntents() {
        val svc = start(CompanionService.ACTION_TRANSLATE_STOP)
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        fun actions() = shadowOf(nm).allNotifications.lastOrNull()?.actions.orEmpty().map { it.title.toString() }
        waitFor("通知にエージェントがある") { "エージェント" in actions() }
        Settings(app).agentEnabled = false
        CompanionService.applyAgentPreference(app)
        waitFor("翻訳と終了だけ残る") { actions() == listOf("翻訳を始める", "終了") }
        AppState.clear()
        for ((i, action) in listOf(CompanionService.ACTION_AGENT, CompanionService.ACTION_SEND_TEXT).withIndex()) {
            svc.onStartCommand(Intent(app, CompanionService::class.java).setAction(action)
                .putExtra(CompanionService.EXTRA_TEXT, "disabled"), 0, i + 2)
            idle()
            assertEquals(Mode.IDLE, AppState.mode.value)
        }
        assertFalse(logged("disabled"))
        Settings(app).agentEnabled = true
        CompanionService.applyAgentPreference(app)
        waitFor("通知の呼び出しが戻る") { "エージェント" in actions() }
    }

    @Test fun mediaButtonWithAgentOffStillGoesForegroundBeforeStopping() {
        // 再生ボタンは startForegroundService で届く。前面に出ずに止まると、実機ではアプリが落ちる
        Settings(app).agentEnabled = false
        val svc = start(Intent.ACTION_MEDIA_BUTTON)
        idle()
        val shadow = shadowOf(svc)
        assertTrue("前面に出ていない", shadow.lastForegroundNotification != null)
        assertTrue("止まっていない", shadow.isStoppedBySelf)
        assertEquals(Mode.IDLE, AppState.mode.value)
        Settings(app).agentEnabled = true
    }
}
