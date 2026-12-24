package io.github.goodlight999.eyewear

import android.app.Application
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import io.github.goodlight999.eyewear.core.VoiceGender
import io.github.goodlight999.eyewear.util.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.Locale
import java.util.concurrent.Executor

/** 読み上げの声を、話している人の性別に合わせて選べるか。 */
@RunWith(RobolectricTestRunner::class)
class SpeakerTest {
    private fun voice(name: String, locale: Locale, network: Boolean = false, notInstalled: Boolean = false) =
        Voice(name, locale, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, network,
            if (notInstalled) setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) else emptySet())

    private val jaF = voice("ja-jp-x-htm-local", Locale.JAPAN)
    private val jaM = voice("ja-jp-x-jac-local", Locale.JAPAN)
    private val jaMNet = voice("ja-jp-x-jad-network", Locale.JAPAN, network = true)
    private val enUsM = voice("en-us-x-iom-local", Locale.US)
    private val enGbM = voice("en-gb-x-rjs-local", Locale.UK)
    private val enUsF = voice("en-us-x-sfg-local", Locale.US, notInstalled = true)

    @Test fun picksByGenderPreferringLocalVoices() {
        val all = listOf(jaF, jaM, jaMNet, enUsM)
        assertEquals(jaM, Speaker.pickVoice(all, Locale.JAPANESE, null, VoiceGender.MALE))
        assertEquals(jaF, Speaker.pickVoice(all, Locale.JAPANESE, null, VoiceGender.FEMALE))
    }

    @Test fun followsTheCountryOfTheDefaultVoice() {
        val all = listOf(enUsM, enGbM)
        assertEquals(enGbM, Speaker.pickVoice(all, Locale.ENGLISH, enGbM, VoiceGender.MALE))
        assertEquals(enUsM, Speaker.pickVoice(all, Locale.US, enGbM, VoiceGender.MALE))
    }

    @Test fun neverPicksNetworkOnlyVoices() {
        val gbNet = voice("en-gb-x-rjs-network", Locale.UK, network = true)
        // 国が合う声が通信専用なら、国が違っても端末内の声を選ぶ
        assertEquals(enUsM, Speaker.pickVoice(listOf(gbNet, enUsM), Locale.UK, null, VoiceGender.MALE))
        assertNull(Speaker.pickVoice(listOf(jaMNet), Locale.JAPANESE, null, VoiceGender.MALE))
    }

    @Test fun skipsVoicesThatAreNotInstalled() {
        assertNull(Speaker.pickVoice(listOf(enUsF, enUsM), Locale.US, null, VoiceGender.FEMALE))
    }

    @Test fun speakerSwitchesVoicesPerUtterance() {
        ShadowTextToSpeech.addVoice(jaF)
        ShadowTextToSpeech.addVoice(jaM)
        ShadowTextToSpeech.addLanguageAvailability(Locale.JAPANESE)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val speaker = Speaker(app, Executor { it.run() }) { 3f }
        val tts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        val shadow = Shadow.extract<ShadowTextToSpeech>(tts)
        shadow.onInitListener.onInit(TextToSpeech.SUCCESS)
        speaker.speak("こんにちは", "ja", gender = VoiceGender.MALE)
        assertEquals(jaM, shadow.currentVoice)
        assertEquals("こんにちは", shadow.lastSpokenText)
        speaker.speak("さようなら", "ja", gender = VoiceGender.FEMALE)
        assertEquals(jaF, shadow.currentVoice)
        speaker.release()
    }

    @Test fun speakingIsReadWithoutWaitingForTheSpeechThread() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.JAPANESE)
        val app = ApplicationProvider.getApplicationContext<Application>()
        // 読み上げのスレッドが動かないあいだも、呼び出し側は待たされず、読み上げ中だとわかる
        val tasks = ArrayList<Runnable>()
        val speaker = Speaker(app, Executor { tasks += it }) { 0f }
        val shadow = Shadow.extract<ShadowTextToSpeech>(ShadowTextToSpeech.getLastTextToSpeechInstance())
        shadow.onInitListener.onInit(TextToSpeech.SUCCESS)
        speaker.speak("こんにちは。", "ja")
        assertTrue(speaker.speaking)
        assertNull("読み上げ側を触るのは読み上げのスレッドだけ", shadow.lastSpokenText)
        tasks.toList().forEach { it.run() }
        assertEquals("こんにちは。", shadow.lastSpokenText)
        assertTrue(speaker.speaking)
    }

    @Test fun nothingIsSpokenAfterRelease() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.JAPANESE)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tasks = ArrayList<Runnable>()
        val speaker = Speaker(app, Executor { tasks += it }) { 0f }
        val shadow = Shadow.extract<ShadowTextToSpeech>(ShadowTextToSpeech.getLastTextToSpeechInstance())
        shadow.onInitListener.onInit(TextToSpeech.SUCCESS)
        // 片づける前に積まれた読み上げも、片づけたあとに読み上げ側へ渡さない
        speaker.speak("まだ読まない。", "ja")
        speaker.release()
        speaker.speak("片づけたあと。", "ja")
        tasks.toList().forEach { it.run() }
        assertNull(shadow.lastSpokenText)
        assertTrue(shadow.isShutdown)
        assertFalse(speaker.speaking)
    }
}
