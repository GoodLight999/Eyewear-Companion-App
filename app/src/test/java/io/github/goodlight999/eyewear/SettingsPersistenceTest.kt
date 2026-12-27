package io.github.goodlight999.eyewear

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.github.goodlight999.eyewear.core.SettingsBackup
import io.github.goodlight999.eyewear.online.KeyVault
import io.github.goodlight999.eyewear.online.SecretStore
import io.github.goodlight999.eyewear.ui.AUTO_SAVE_MS
import io.github.goodlight999.eyewear.ui.SecretField
import io.github.goodlight999.eyewear.ui.pastedOver
import io.github.goodlight999.eyewear.ui.validKey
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
            catchUpRate = 250
            glossary = "check-in => チェックイン"
            onlineFallback = false
            setApiKey(ApiKeys.GEMINI_FREE, "AIzaTestKey123")
        }
        // 起動し直したときと同じく、新しく作って読む
        val s = Settings(app, PlainVault(app))
        assertEquals(TranslateEngine.ONLINE_FREE, s.translateEngine)
        assertEquals(140, s.speechRate)
        assertEquals(250, s.catchUpRate)
        assertEquals("check-in => チェックイン", s.glossary)
        assertFalse(s.onlineFallback)
        assertEquals("AIzaTestKey123", s.apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun aPastedKeyIsSavedWithoutPressingAnything() {
        val s = Settings(app, PlainVault(app))
        compose.mainClock.autoAdvance = false
        compose.setContent { SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("AIzaPasted4567890123456")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS + 200)
        compose.waitForIdle()
        assertEquals("AIzaPasted4567890123456", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun aKeyIsSavedWhenTheFieldLeavesTheScreenBeforeTheWait() {
        val s = Settings(app, PlainVault(app))
        var shown by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent { if (shown) SecretField(s, ApiKeys.OPENAI, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("sk-left-early-1234567890")
        compose.mainClock.advanceTimeBy(100)
        // 自動保存を待たずに画面から外す（下へ流した・アプリを閉じた）
        shown = false
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals("sk-left-early-1234567890", Settings(app, PlainVault(app)).apiKey(ApiKeys.OPENAI))
    }

    @Test fun deviceTranslationDoesNotComposeOnlineCredentials() {
        val s = Settings(app, PlainVault(app))
        compose.setContent { io.github.goodlight999.eyewear.ui.OnlineTranslateSettings(s, TranslateEngine.DEVICE) }
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("API キー（オンライン翻訳用）").assertDoesNotExist()
    }

    @Test fun onlineTranslationKeepsAllThreeKeyFields() {
        val s = Settings(app, PlainVault(app)).apply { translateEngine = TranslateEngine.ONLINE_FREE }
        compose.setContent { io.github.goodlight999.eyewear.ui.OnlineTranslateSettings(s, s.translateEngine) }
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

    @Test fun theCatchUpSpeedStaysInItsRange() {
        val s = Settings(app, PlainVault(app))
        assertEquals(200, s.catchUpRate)
        s.catchUpRate = 900
        assertEquals(Settings.MAX_CATCH_UP_RATE, s.catchUpRate)
        s.catchUpRate = 10
        assertEquals(Settings.MIN_CATCH_UP_RATE, s.catchUpRate)
    }

    @Test fun importingAnotherFileChangesNothing() {
        val s = Settings(app, PlainVault(app)).apply { speechRate = 130 }
        val failed = runCatching { s.importBackup("""{"format":"something-else"}""") }.exceptionOrNull()
        assertTrue(failed is SettingsBackup.BadFile)
        assertEquals(130, Settings(app, PlainVault(app)).speechRate)
    }

    @Test fun typingOverASavedKeyDoesNotReplaceItUnlessSaveIsPressed() {
        val s = Settings(app, PlainVault(app)).apply { setApiKey(ApiKeys.GEMINI_FREE, "AIzaGoodKey1234567890") }
        var shown by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent { if (shown) SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        // 誤って1文字打って手を止め、そのまま画面を離れる
        compose.onNode(hasSetTextAction()).performTextInput("a")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 3)
        shown = false
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals("AIzaGoodKey1234567890", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun aKeyTypedByHandWithPausesIsSavedWhole() {
        val s = Settings(app, PlainVault(app))
        var shown by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent { if (shown) SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("AIzaSyHalfTypedKey123")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        // 続きを打つ（試験では、欄の文字を打ち終えた全体に入れ替えて真似る）
        compose.onNode(hasSetTextAction()).performTextReplacement("AIzaSyHalfTypedKey123RestOfTheKey456789")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        shown = false
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals("AIzaSyHalfTypedKey123RestOfTheKey456789", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun aStrayLetterAndSaveDoNotReplaceASavedKey() {
        val s = Settings(app, PlainVault(app)).apply { setApiKey(ApiKeys.GEMINI_FREE, "AIzaGoodKey1234567890") }
        compose.setContent { SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("a")
        compose.onNodeWithText("保存").performClick()
        compose.waitForIdle()
        assertEquals("AIzaGoodKey1234567890", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun aStrayLetterSavedByHandDoesNotReplaceAnAutoSavedKey() {
        val s = Settings(app, PlainVault(app))
        var shown by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent { if (shown) SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("AIzaWholeKey1234567890")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        // 全部選んで1文字に打ち替え、「保存」を押してしまう
        compose.onNode(hasSetTextAction()).performTextReplacement("a")
        compose.onNodeWithText("保存").performClick()
        // 自動保存の時間と、画面を離れたときの保存まで進めても置き換わらない
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        shown = false
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals("AIzaWholeKey1234567890", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun aStrayLetterLeftInTheFieldDoesNotReplaceAnAutoSavedKey() {
        val s = Settings(app, PlainVault(app))
        var shown by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent { if (shown) SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("AIzaWholeKey1234567890")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        compose.onNode(hasSetTextAction()).performTextReplacement("a")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        shown = false
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals("AIzaWholeKey1234567890", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun pastingTheSameKeyTwiceDoesNotSaveItJoined() {
        val s = Settings(app, PlainVault(app))
        var shown by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent { if (shown) SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("AIzaWholeKey1234567890")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        compose.onNode(hasSetTextAction()).performTextInput("AIzaWholeKey1234567890")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        shown = false
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals("AIzaWholeKey1234567890", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun pastingADifferentKeyOverAnAutoSavedOneSavesOnlyTheNewKey() {
        val s = Settings(app, PlainVault(app))
        var shown by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent { if (shown) SecretField(s, ApiKeys.OPENAI, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("sk-proj-OldKeyAbcdefghij123")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        // 新しいキーをコピーして、欄に長押しで貼る（前の文字の後ろに入る）
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", "sk-proj-NewKeyKlmnopqrst456"))
        compose.onNode(hasSetTextAction()).performTextInput("sk-proj-NewKeyKlmnopqrst456")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        shown = false
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals("sk-proj-NewKeyKlmnopqrst456", Settings(app, PlainVault(app)).apiKey(ApiKeys.OPENAI))
    }

    @Test fun keyShapeRules() {
        val gemini = "AIzaSyA1b2C3d4E5f6G7h8I9j0KlMnOpQrStUvW"
        assertEquals(39, gemini.length)
        assertTrue(validKey(gemini))
        // 本物の Gemini のキーの中に、たまたま AIza があっても通す
        assertTrue(validKey("AIzaSyA1b2C3AIza5f6G7h8I9j0KlMnOpQrStUv"))
        assertTrue(validKey("sk-proj-" + "a1B2_c3-D4".repeat(16)))
        assertFalse(validKey(gemini + gemini))
        assertFalse(validKey("https://example.com/AIzaSy1234567890"))
        assertFalse(validKey("sk-proj-aaaaaaaaaaaaaaaaaaaaa" + "sk-proj-bbbbbbbbbbbbbbbbb"))
        val k = "AIzaSyNewKey1234567890abcdefghijklmnopq"
        val old = "AIzaSyOldKey1234567890abcdefghijklmnopq"
        // 末尾・先頭・途中に貼ったら、貼ったキーだけ
        assertEquals(k, pastedOver(old, old + k, k))
        assertEquals(k, pastedOver(old, k + old, k))
        assertEquals(k, pastedOver(old, old.take(10) + k + old.drop(10), k))
        // 前半を打ってから後半を貼ったら、欄全体
        assertEquals(k, pastedOver("AIzaSy", k, k.drop(6)))
        // 自動入力などで欄ごと入れ替わった（クリップボードは関係ない）
        assertEquals(k, pastedOver("AIza", k, "something else"))
        // クリップボードと合わない（キーボードの履歴から入れた・読めなかった）ときも、入ったキーだけ
        assertEquals(k, pastedOver("a", "a" + k, null))
        assertEquals(k, pastedOver(old, k + old, null))
        assertEquals(k, pastedOver(old, old.take(10) + k + old.drop(10), "sk-proj-SomethingElse1234567890"))
        assertEquals(k, pastedOver("AIzaSy", k, null))
        // 前半に空白を打ってから後半を貼っても、後半だけにはしない
        assertEquals("AIzaSy " + k.drop(6), pastedOver("AIzaSy ", "AIzaSy " + k.drop(6), k.drop(6)))
        // 打っているだけ
        assertEquals("abcd", pastedOver("abc", "abcd", null))
        // 違う2つの Gemini のキーがつながったものははねる
        assertFalse(validKey(old + k))
    }

    @Test fun typingContinuesToSaveAfterAnEarlyDone() {
        // 手で打っている途中で完了を押してはねられても、続きを打てば自動で保存される
        val s = Settings(app, PlainVault(app))
        var shown by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent { if (shown) SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("AIzaSyD")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        // 手で打つので、少しずつ入る（20字以上がまとめて入ると貼り付けとみなす）
        compose.onNode(hasSetTextAction()).performTextReplacement("AIzaSyDRestOfTheKey")
        compose.onNode(hasSetTextAction()).performTextReplacement("AIzaSyDRestOfTheKey45678901234")
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        shown = false
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals("AIzaSyDRestOfTheKey45678901234", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun aShortTextIsNotSavedAsAKey() {
        val s = Settings(app, PlainVault(app))
        var shown by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent { if (shown) SecretField(s, ApiKeys.OPENAI, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("a")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.mainClock.advanceTimeBy(AUTO_SAVE_MS * 2)
        shown = false
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertNull(Settings(app, PlainVault(app)).apiKey(ApiKeys.OPENAI))
    }

    @Test fun saveReplacesASavedKey() {
        val s = Settings(app, PlainVault(app)).apply { setApiKey(ApiKeys.GEMINI_FREE, "AIzaOldKey1234567890") }
        compose.setContent { SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNode(hasSetTextAction()).performTextInput("AIzaNewKey1234567890")
        compose.onNodeWithText("保存").performClick()
        compose.waitForIdle()
        assertEquals("AIzaNewKey1234567890", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun pastingSomethingThatIsNotAKeyDoesNotTouchTheSavedKey() {
        val s = Settings(app, PlainVault(app)).apply { setApiKey(ApiKeys.GEMINI_FREE, "AIzaGoodKey1234567890") }
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", "https://example.com/page"))
        compose.setContent { SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNodeWithText("貼り付けて保存").performClick()
        compose.waitForIdle()
        assertEquals("AIzaGoodKey1234567890", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
        compose.onNodeWithText("コピーした文字がキーに見えないので、保存しませんでした").assertExists()
    }

    @Test fun pastingAKeySavesItAtOnce() {
        val s = Settings(app, PlainVault(app))
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", " AIzaPastedKey1234567890 \n"))
        compose.setContent { SecretField(s, ApiKeys.GEMINI_FREE, "キー") }
        compose.onNodeWithText("貼り付けて保存").performClick()
        compose.waitForIdle()
        assertEquals("AIzaPastedKey1234567890", Settings(app, PlainVault(app)).apiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun oddValuesInAnImportedFileDoNotBreakReading() {
        // 別の版のファイルや手で直したファイル: 型違い・ない名前の選択肢・範囲外の数
        val file = """{"format":"eyewear-companion-settings","version":1,"settings":{
            "speechRate":{"t":"s","v":"130"},
            "defaultTarget":{"t":"s","v":"NO_SUCH_AGENT"},
            "agentMic":{"t":"i","v":3},
            "historyTurns":{"t":"i","v":-1},
            "asrThreads":{"t":"i","v":0},
            "llmThreads":{"t":"i","v":9999},
            "speakTranslation":{"t":"s","v":"yes"}
        }}"""
        Settings(app, PlainVault(app)).importBackup(file)
        val s = Settings(app, PlainVault(app))
        assertEquals(DEFAULT_RATE, s.speechRate)
        assertEquals(io.github.goodlight999.eyewear.core.AgentTarget.CLAUDE, s.defaultTarget)
        assertEquals(MicSource.GLASSES, s.agentMic)
        assertEquals(0, s.historyTurns)
        assertTrue(s.asrThreads in 1..8)
        assertTrue(s.llmThreads in 1..8)
        s.speakTranslation // 落ちない
    }

    private companion object { const val DEFAULT_RATE = 120 }

    @Test fun importSkipsValuesWhoseTypeDiffersFromWhatIsSaved() {
        val s = Settings(app, PlainVault(app)).apply { speechRate = 130 }
        val r = s.importBackup("""{"format":"eyewear-companion-settings","version":1,"settings":{"speechRate":{"t":"s","v":"120"}}}""")
        assertEquals(1, r.skipped)
        assertEquals(130, Settings(app, PlainVault(app)).speechRate)
    }
}
