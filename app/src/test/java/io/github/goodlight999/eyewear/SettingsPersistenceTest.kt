package io.github.goodlight999.eyewear

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import io.github.goodlight999.eyewear.core.SettingsBackup
import io.github.goodlight999.eyewear.online.KeyVault
import io.github.goodlight999.eyewear.online.SecretStore
import io.github.goodlight999.eyewear.ui.AUTO_SAVE_MS
import io.github.goodlight999.eyewear.ui.SecretField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 設定とキーが、画面を閉じても・アプリを起動し直しても残るか。書き出しと読み込み。 */
@RunWith(RobolectricTestRunner::class)
class SettingsPersistenceTest {
    @get:Rule val compose = createComposeRule()
    private val app: Application = ApplicationProvider.getApplicationContext()

    /** 端末の鍵は Robolectric にないので、暗号化しない置き場で試す（保存先の SharedPreferences は本物と同じく残る）。 */
    private class PlainVault(context: Context) : KeyVault {
        private val p = context.getSharedPreferences("test-secrets", Context.MODE_PRIVATE)
        override fun get(name: String): String? = p.getString(name, null)
        override fun put(name: String, value: String?): SecretStore.PutResult {
            p.edit().apply { if (value == null) remove(name) else putString(name, value) }.commit()
            return SecretStore.PutResult.OK
        }
    }

    @Before fun clean() {
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("test-secrets", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun settingsAreStillThereAfterARestart() {
        Settings(app, PlainVault(app)).apply {
            translateEngine = TranslateEngine.ONLINE_FREE
            speechRate = 140
            glossary = "check-in => チェックイン"
            onlineFallback = false
            setApiKey(ApiKeys.GEMINI_FREE, "AIzaTestKey123")
        }
        // 起動し直したときと同じく、新しく作って読む
        val s = Settings(app, PlainVault(app))
        assertEquals(TranslateEngine.ONLINE_FREE, s.translateEngine)
        assertEquals(140, s.speechRate)
        assertEquals("check-in => チェックイン", s.glossary)
        assertFalse(s.onlineFallback)
        assertEquals("AIzaTestKey123", s.apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun aPastedKeyIsSavedWithoutPressingAnything() {
        val s = Settings(app, PlainVault(app))
        compose.mainClock.autoAdvance = false
        compose.setContent { SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("AIzaPasted456")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS + 200)
        compose.waitForIdle()
        assertEquals("AIzaPasted456", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun aKeyIsSavedWhenTheFieldLeavesTheScreenBeforeTheWait() {
        val s = Settings(app, PlainVault(app))
        var shown by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent { if (shown) SecretField(s, ApiKeys.OPENAI, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("sk-left-early")
        compose.mainClock.advanceTimeBy(100)
        // 自動保存を待たずに画面から外す（下へ流した・アプリを閉じた）
        shown = false
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals("sk-left-early", Settings(app, PlainVault(app)).apiKey(ApiKeys.OPENAI))
    }

    @Test fun keyFieldsAndTheSaveButtonShowEvenWithDeviceTranslation() {
        // 端末の翻訳を選んでいるときも、キーの欄と「貼り付けて保存」は出る（1012 では隠れていた）
        val s = Settings(app, PlainVault(app)).apply { translateEngine = TranslateEngine.DEVICE }
        compose.setContent { io.github.goodlight999.eyewear.ui.OnlineTranslateSettings(s) }
        assertEquals(3, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        assertEquals(3, compose.onAllNodesWithText("貼り付けて保存").fetchSemanticsNodes().size)
        assertEquals(3, compose.onAllNodesWithText("○ まだ入っていません").fetchSemanticsNodes().size)
    }

    @Test fun savedStateIsShownClearly() {
        val s = Settings(app, PlainVault(app)).apply { setApiKey(ApiKeys.GEMINI_FREE, "AIzaShown123") }
        compose.setContent { SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNodeWithText("● 保存済み").assertExists()
    }

    @Test fun exportAndImportBringEverythingBack() {
        val s = Settings(app, PlainVault(app)).apply {
            targetLang = "en"
            speechVolume = 150
            voiceMode = VoiceMode.MALE
            context = "会議"
            setExtraNames(io.github.goodlight999.eyewear.core.AgentTarget.CLAUDE, "くろーど")
            setApiKey(ApiKeys.GEMINI_PAID, "AIzaPaid789")
            addOnlineUsage(60.0, 30.0, 0.5)
        }
        val withKeys = s.exportBackup(includeKeys = true)
        val withoutKeys = s.exportBackup(includeKeys = false)
        assertTrue(withKeys.contains("AIzaPaid789"))
        assertFalse(withoutKeys.contains("AIzaPaid789"))
        assertFalse("利用量の記録は書き出さない", withKeys.contains("onlineInputSec"))

        // 入れ直したつもりで全部消してから読み込む
        clean()
        val fresh = Settings(app, PlainVault(app))
        assertNull(fresh.apiKey(ApiKeys.GEMINI_PAID))
        val r = fresh.importBackup(withKeys)
        assertEquals(1, r.keysSaved)
        assertEquals(0, r.keysFailed)
        val back = Settings(app, PlainVault(app))
        assertEquals("en", back.targetLang)
        assertEquals(150, back.speechVolume)
        assertEquals(VoiceMode.MALE, back.voiceMode)
        assertEquals("会議", back.context)
        assertEquals("くろーど", back.extraNames(io.github.goodlight999.eyewear.core.AgentTarget.CLAUDE))
        assertEquals("AIzaPaid789", back.apiKey(ApiKeys.GEMINI_PAID))
    }

    @Test fun importingAnotherFileChangesNothing() {
        val s = Settings(app, PlainVault(app)).apply { speechRate = 130 }
        val failed = runCatching { s.importBackup("""{"format":"something-else"}""") }.exceptionOrNull()
        assertTrue(failed is SettingsBackup.BadFile)
        assertEquals(130, Settings(app, PlainVault(app)).speechRate)
    }
}
