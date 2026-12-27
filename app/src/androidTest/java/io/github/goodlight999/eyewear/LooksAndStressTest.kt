package io.github.goodlight999.eyewear

import android.Manifest
import android.app.DownloadManager
import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.github.goodlight999.eyewear.core.ModelStatus
import io.github.goodlight999.eyewear.model.ModelCatalog
import io.github.goodlight999.eyewear.model.ModelJobs
import io.github.goodlight999.eyewear.service.CompanionService
import io.github.goodlight999.eyewear.ui.DiagnosticsActivity
import io.github.goodlight999.eyewear.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 実機で見つかった種類の見落としを、エミュレータで実際に動かして確かめる。
 * 画面写真は /sdcard/Download/eyewear-shots/ に残し、CI が持ち帰って人が目で見る。
 */
@RunWith(AndroidJUnit4::class)
class LooksAndStressTest {
    @get:Rule val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.POST_NOTIFICATIONS,
        Manifest.permission.BLUETOOTH_CONNECT,
    )
    @get:Rule val compose = createEmptyComposeRule()

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = inst.targetContext
    private val dir = "/sdcard/Download/eyewear-shots"

    private fun sh(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).bufferedReader().use { it.readText() }

    @Before fun prepare() {
        sh("mkdir -p $dir")
        sh("settings put system accelerometer_rotation 0")
    }

    @After fun restore() {
        sh("cmd uimode night no")
        sh("settings put system font_scale 1.0")
        sh("settings put system user_rotation 0")
        sh("wm user-rotation lock 0")
        sh("svc wifi enable")
        CompanionService.send(context, CompanionService.ACTION_QUIT)
        ModelCatalog.ALL.forEach { ModelJobs.cancel(context, it) }
        Thread.sleep(1500)
    }

    private fun shoot(name: String) {
        inst.waitForIdleSync()
        Thread.sleep(700)
        sh("screencap -p $dir/$name.png")
    }

    /** いま開いている画面の大きさで、下から上へなぞってめくる（横向きでも正しい座標になるように）。 */
    private fun scrollDown(sc: ActivityScenario<*>) {
        var w = 0; var h = 0
        sc.onActivity { a -> w = a.window.decorView.width; h = a.window.decorView.height }
        sh("input swipe ${w / 2} ${h * 3 / 4} ${w / 2} ${h / 4} 400")
    }

    private fun configure(night: Boolean, font: Float, landscape: Boolean) {
        sh("cmd uimode night ${if (night) "yes" else "no"}")
        sh("settings put system font_scale $font")
        sh("settings put system user_rotation ${if (landscape) 1 else 0}")
        sh("wm user-rotation lock ${if (landscape) 1 else 0}")
        Thread.sleep(1500)
    }

    private fun tour(tag: String, pages: Int) {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            shoot("$tag-home")
            for (tab in listOf("メガネ", "記録", "設定")) {
                compose.onNodeWithText(tab).assertIsDisplayed().performClick()
                compose.waitForIdle()
                shoot("$tag-$tab")
            }
            for (label in listOf("翻訳方式", "翻訳の設定", "読み上げ", "エージェント",
                "呼び名と送信先", "端末のモデル", "処理とメモリ", "設定の移行", "権限と常駐")) {
                scrollTo(label)
                compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()
                compose.waitForIdle()
                shoot("$tag-$label")
                if (pages > 12) { scrollDown(sc); shoot("$tag-$label-more") }
                sc.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                compose.waitForIdle()
            }
        }
        ActivityScenario.launch(DiagnosticsActivity::class.java).use { sc ->
            for (i in 0 until 6) { shoot("$tag-diag-%02d".format(i)); scrollDown(sc) }
        }
    }

    @Test fun screensInLightDarkLargeTextAndLandscape() {
        configure(night = false, font = 1.0f, landscape = false); tour("light", 12)
        configure(night = true, font = 1.0f, landscape = false); tour("dark", 12)
        configure(night = true, font = 2.0f, landscape = false); tour("dark-font2", 20)
        configure(night = true, font = 1.0f, landscape = true); tour("dark-land", 20)
        configure(night = false, font = 1.3f, landscape = true); tour("light-font13-land", 20)
    }

    @Test fun switchingDarkModeWhileOpenKeepsTheScreenWorking() {
        configure(night = false, font = 1.0f, landscape = false)
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            shoot("switch-0-light")
            sh("cmd uimode night yes"); Thread.sleep(2500)
            shoot("switch-1-dark")
            compose.onNodeWithText("Eyewear Companion").assertExists()
            sh("settings put system user_rotation 1"); sh("wm user-rotation lock 1"); Thread.sleep(2500)
            shoot("switch-2-dark-land")
            compose.onNodeWithText("Eyewear Companion").assertExists()
            sc.moveToState(Lifecycle.State.CREATED)
            Thread.sleep(1500)
            sc.moveToState(Lifecycle.State.RESUMED)
            compose.onNodeWithText("Eyewear Companion").assertExists()
        }
    }

    // ---- 取得の連打・同時・取り消し・回転・通信切れ ----

    /** このアプリが頼んだ取得のうち、題名が [prefix] で始まるものの数と状態。 */
    private fun downloads(prefix: String): List<Int> {
        val out = ArrayList<Int>()
        context.getSystemService(DownloadManager::class.java).query(DownloadManager.Query()).use { c ->
            val title = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
            val status = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            while (c.moveToNext()) if (c.getString(title)?.startsWith(prefix) == true) out += c.getInt(status)
        }
        return out
    }

    private fun scrollTo(text: String) = compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))

    private fun openModels() {
        compose.onNodeWithText("設定").performClick()
        scrollTo("端末のモデル")
        compose.onNodeWithText("端末のモデル").performScrollTo().assertIsDisplayed().performClick()
    }

    private fun waitFor(ms: Long, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(200) }
        return cond()
    }

    @Test fun hammeringTheGetButtonRequestsEachFileOnce() {
        val vad = ModelCatalog.VAD
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            openModels()
            scrollTo(vad.label)
            waitFor(5000) { ModelJobs.status.value[vad.id] != null }
            if (ModelJobs.status.value[vad.id] !is ModelStatus.Ready) {
                val get = compose.onAllNodesWithText("取得")[0]
                repeat(8) { runCatching { get.performClick() } }
                // 押しているあいだに画面を回しても、受け付けた処理は続く
                sc.recreate()
                waitFor(15_000) { vad.id !in ModelJobs.busy.value }
                val rows = downloads(vad.label)
                assertTrue("VAD の取得が ${rows.size} 件: $rows", rows.size <= 1)
                shoot("hammer-after")
            }
        }
    }

    @Test fun bulkDownloadThenCancelAll() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openModels()
            scrollTo("選んでいるモデルをまとめて取得")
            repeat(3) { compose.onNodeWithText("選んでいるモデルをまとめて取得").performClick() }
            waitFor(20_000) { ModelJobs.busy.value.isEmpty() }
            for (spec in ModelCatalog.ALL) {
                val rows = downloads(spec.label)
                assertTrue("${spec.label} が ${rows.size} 件（ファイルは ${spec.files.size}）", rows.size <= spec.files.size)
            }
            shoot("bulk-started")
            waitFor(5000) { ModelJobs.status.value.values.any { it is ModelStatus.Downloading } }
            if (ModelJobs.status.value.values.any { it is ModelStatus.Downloading }) {
                scrollTo("取得中をすべて取り消す")
                compose.onNodeWithText("取得中をすべて取り消す").performClick()
                compose.onNodeWithText("取り消す").performClick()
                waitFor(20_000) { ModelJobs.busy.value.isEmpty() && ModelJobs.status.value.values.none { it is ModelStatus.Downloading } }
                val active = ModelCatalog.ALL.flatMap { downloads(it.label) }
                    .filter { it != DownloadManager.STATUS_SUCCESSFUL && it != DownloadManager.STATUS_FAILED }
                assertEquals("取り消したあとに残った取得: $active", 0, active.size)
                shoot("bulk-cancelled")
            }
        }
    }

    @Test fun losingWifiShowsWhyTheDownloadWaits() {
        val spec = ModelCatalog.PLAMO_08B
        sh("svc wifi disable")
        Thread.sleep(2000)
        ActivityScenario.launch(MainActivity::class.java).use {
            openModels()
            scrollTo(spec.label)
            ModelJobs.download(context, spec)
            val waited = waitFor(20_000) { (ModelJobs.status.value[spec.id] as? ModelStatus.Downloading)?.note != null }
            println("Wi-Fi を切ったときの表示: ${ModelJobs.status.value[spec.id]}")
            shoot("wifi-off")
            assertTrue("理由が表示されません: ${ModelJobs.status.value[spec.id]}", waited)
            sh("svc wifi enable")
        }
    }

    @Test fun translationStartsReportClearlyWhileAModelDownloads() {
        val spec = ModelCatalog.PLAMO_2B
        ActivityScenario.launch(MainActivity::class.java).use {
            ModelJobs.download(context, spec)
            waitFor(10_000) { spec.id !in ModelJobs.busy.value }
            AppState.clear()
            compose.onNodeWithText("翻訳を始める").performScrollTo().assertIsDisplayed().performClick()
            val ok = waitFor(15_000) { AppState.log.value.any { it.text.contains("まだ端末にありません") || it.text.contains("取得中") } }
            val log = AppState.log.value.joinToString("\n") { "${it.kind}: ${it.text}" }
            println(log)
            assertTrue(log, ok)
            assertTrue(log, AppState.log.value.none { it.kind == "起動失敗" })
        }
    }

    @Test fun optionalAgent() {
        configure(night = true, font = 1f, landscape = false)
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            fun toggle() {
                compose.onNodeWithText("設定").performClick()
                val label = "AIエージェントを使う"
                scrollTo(label)
                compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()
                compose.waitForIdle()
            }
            toggle()
            shoot("off-settings")
            compose.onNodeWithText("ホーム").performClick()
            compose.waitForIdle()
            sc.recreate()
            compose.onNodeWithText("翻訳を始める").assertIsDisplayed()
            compose.onNodeWithText("AI に依頼").assertDoesNotExist()
            assertTrue(!Settings(context).agentEnabled)
            shoot("off-home")
            toggle()
            compose.onNodeWithText("ホーム").performClick()
            scrollTo("エージェントに話す")
            compose.onNodeWithText("エージェントに話す").assertIsDisplayed()
            shoot("on-home")
        }
    }
}
