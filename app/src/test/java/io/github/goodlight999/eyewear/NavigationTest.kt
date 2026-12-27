package io.github.goodlight999.eyewear

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

    @Test fun settingsAreSeparateAndBackReturnsToHome() {
        compose.onNodeWithText("翻訳を始める").assertExists()
        compose.onNodeWithText("翻訳方式とAPIキー").assertDoesNotExist()
        compose.onNodeWithText("設定").performClick()
        compose.onNodeWithText("翻訳の設定").performScrollTo().performClick()
        compose.onNodeWithText("日本語の文体").assertExists()
        compose.onNodeWithContentDescription("戻る").performClick()
        compose.onNodeWithText("アプリ設定").assertExists()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Eyewear Companion").assertExists()
    }
}
