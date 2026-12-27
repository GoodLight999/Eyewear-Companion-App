package io.github.goodlight999.eyewear

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import io.github.goodlight999.eyewear.ui.MainActivity
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun swappingLanguagesPersistsBothDirections() {
        val settings = Settings(compose.activity)
        val before = settings.sourceLang to settings.targetLang
        compose.onNodeWithContentDescription("言語を入れ替える").performClick()
        compose.runOnIdle {
            assertEquals(before.second to before.first, settings.sourceLang to settings.targetLang)
        }
        compose.onNodeWithContentDescription("言語を入れ替える").performClick()
        compose.runOnIdle {
            assertEquals(before, settings.sourceLang to settings.targetLang)
        }
    }

    @Test fun switchingEnginesChangesTheControlsOnTheSamePage() {
        val device = TranslateEngine.DEVICE.label
        val online = TranslateEngine.ONLINE_FREE.label
        val download = "翻訳に必要なモデルをダウンロード"
        val keys = "API キー（オンライン翻訳用）"
        compose.onNodeWithText(device).performClick()
        compose.onNodeWithText("翻訳の書き起こし").assertExists()
        compose.onNodeWithText("翻訳モデル").assertExists()
        compose.onNodeWithText(keys).assertDoesNotExist()
        compose.onNodeWithText(device).performClick()
        compose.onNodeWithText(online).performClick()
        compose.onNodeWithText(keys).assertExists()
        compose.onNodeWithText("翻訳モデル").assertDoesNotExist()
        compose.onNodeWithText(online).performClick()
        compose.onNodeWithText(device).performClick()
        compose.onNodeWithText(keys).assertDoesNotExist()
        compose.onNodeWithText("エージェントの書き起こし").assertDoesNotExist()
        compose.onNodeWithTag("page-ENGINE").performScrollToNode(hasText(download))
        compose.onNodeWithText(download).assertExists()
    }

    @Test fun settingsAreSeparateAndBackReturnsToHome() {
        compose.onNodeWithText("翻訳を始める").assertExists()
        compose.onNodeWithText("翻訳方式").assertDoesNotExist()
        compose.onNodeWithText("設定").performClick()
        compose.onNodeWithText("翻訳の設定").performScrollTo().performClick()
        compose.onNodeWithText("日本語の文体").assertExists()
        compose.onNodeWithContentDescription("戻る").performClick()
        compose.onNodeWithText("アプリ設定").assertExists()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Eyewear Companion").assertExists()
    }

    @Test fun agentSwitchPersistsAndLeavesTranslationOnHome() {
        fun toggle() {
            compose.onNodeWithText("設定").performClick()
            val label = "AIエージェントを使う"
            compose.onNodeWithTag("page-SETTINGS").performScrollToNode(hasText(label))
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNodeWithText("ホーム").performClick()
        }
        toggle()
        compose.runOnIdle { assertEquals(false, Settings(compose.activity).agentEnabled) }
        compose.onNodeWithText("翻訳を始める").assertExists()
        compose.onNodeWithText("AI に依頼").assertDoesNotExist()
        compose.onNodeWithText("エージェントに話す").assertDoesNotExist()
        toggle()
        compose.onNodeWithTag("page-HOME").performScrollToNode(hasText("エージェントに話す"))
        compose.onNodeWithText("エージェントに話す").assertExists()
    }
}
