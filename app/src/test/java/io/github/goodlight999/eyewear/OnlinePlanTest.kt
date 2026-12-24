package io.github.goodlight999.eyewear

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.goodlight999.eyewear.core.PlamoPrompt
import io.github.goodlight999.eyewear.online.OnlinePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 設定からオンライン翻訳の繋ぎ方を決める部分。 */
@RunWith(RobolectricTestRunner::class)
class OnlinePlanTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun nothingIsSentWhenNoInstructionsAreSet() {
        assertNull(OnlinePlan.instructions(Settings(app)))
    }

    @Test fun contextGlossaryAndFormBecomeInstructions() {
        val s = Settings(app).apply {
            context = "ホテルのフロントでの会話"
            glossary = "check-in => チェックイン\n壊れた行"
            form = PlamoPrompt.Form.POLITE
            targetLang = "ja"
        }
        val text = OnlinePlan.instructions(s)!!
        assertTrue(text.contains("ホテルのフロントでの会話"))
        assertTrue(text.contains("check-in => チェックイン"))
        assertTrue(text.contains("desu/masu"))
    }

    @Test fun voiceFollowsTheVoiceSetting() {
        assertNull(OnlinePlan.voiceName(VoiceMode.MATCH_SPEAKER))
        assertEquals("Kore", OnlinePlan.voiceName(VoiceMode.FEMALE))
        assertEquals("Charon", OnlinePlan.voiceName(VoiceMode.MALE))
    }

    @Test fun missingKeyIsReported() {
        val s = Settings(app).apply { translateEngine = TranslateEngine.ONLINE_PAID; paidProvider = io.github.goodlight999.eyewear.core.online.OnlineProvider.OPENAI }
        val r = OnlinePlan.from(s)
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message!!.contains("OpenAI のキー"))
    }

    @Test fun keysWithFullWidthCharactersAreRejected() {
        val s = Settings(app)
        val r = s.setApiKey(ApiKeys.GEMINI_FREE, "ＡＢＣ123")
        assertTrue(!r.saved)
        assertTrue(r.message!!.contains("使えない文字"))
        assertTrue(!s.hasApiKey(ApiKeys.GEMINI_FREE))
    }

    @Test fun usageIsCountedPerDay() {
        val s = Settings(app)
        s.addOnlineUsage(30.0, 20.0, 0.01)
        s.addOnlineUsage(30.0, 10.0, 0.02)
        val d = s.onlineToday()
        assertEquals(60.0, d.inputSec, 1e-3)
        assertEquals(30.0, d.outputSec, 1e-3)
        assertEquals(0.03, d.costUsd, 1e-4)
    }
}
