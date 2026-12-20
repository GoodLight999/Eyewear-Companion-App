package io.github.goodlight999.eyewear.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoicePitchTest {
    /** 基本周波数 f0 と倍音を重ねた、話し声に似た音。ゆらぎと雑音も足す。 */
    private fun voice(f0: Double, seconds: Double = 1.5, rate: Int = 16_000, seed: Int = 1): FloatArray {
        val r = Random(seed)
        val n = (seconds * rate).toInt()
        var phase = 0.0
        return FloatArray(n) { i ->
            val f = f0 * (1 + 0.03 * sin(2 * PI * 4 * i / rate)) // ビブラート ±3%
            phase += 2 * PI * f / rate
            var s = 0.0
            for (h in 1..6) s += sin(h * phase) / h
            (0.2 * s + 0.01 * (r.nextDouble() - 0.5)).toFloat()
        }
    }

    @Test fun findsTypicalMaleAndFemalePitch() {
        for (f0 in listOf(95.0, 120.0, 150.0, 190.0, 220.0, 280.0)) {
            val hz = assertNotNull(VoicePitch.medianHz(voice(f0)), "f0=$f0")
            assertTrue(abs(hz - f0) / f0 < 0.06, "f0=$f0 推定=$hz")
        }
    }

    @Test fun silenceAndNoiseGiveNoPitch() {
        assertNull(VoicePitch.medianHz(FloatArray(16_000)))
        val r = Random(3)
        assertNull(VoicePitch.medianHz(FloatArray(16_000) { (r.nextFloat() - 0.5f) * 0.4f }))
        assertNull(VoicePitch.medianHz(FloatArray(100)))
    }

    @Test fun quietPartsAreIgnored() {
        // 前半は小さな雑音、後半だけ男声
        val r = Random(5)
        val x = FloatArray(16_000) { (r.nextFloat() - 0.5f) * 0.002f } + voice(110.0, 1.0)
        val hz = assertNotNull(VoicePitch.medianHz(x))
        assertTrue(abs(hz - 110) < 8, "推定=$hz")
    }

    @Test fun guessKeepsTheLastClearAnswer() {
        val g = SpeakerVoiceGuess()
        assertNull(g.update(null))
        assertNull(g.update(162f)) // あいだの高さだけでは決めない
        assertEquals(VoiceGender.MALE, g.update(118f))
        assertEquals(VoiceGender.MALE, g.update(165f))
        assertEquals(VoiceGender.MALE, g.update(null))
        assertEquals(VoiceGender.FEMALE, g.update(215f))
        g.reset()
        assertNull(g.current)
    }

    @Test fun endToEndFromAudio() {
        val g = SpeakerVoiceGuess()
        assertEquals(VoiceGender.MALE, g.update(VoicePitch.medianHz(voice(105.0))))
        assertEquals(VoiceGender.FEMALE, g.update(VoicePitch.medianHz(voice(230.0))))
    }
}

class TtsVoicesTest {
    @Test fun googleNames() {
        assertEquals(VoiceGender.FEMALE, TtsVoices.genderOf("ja-jp-x-htm-local"))
        assertEquals(VoiceGender.MALE, TtsVoices.genderOf("ja-jp-x-jac-network"))
        assertEquals(VoiceGender.MALE, TtsVoices.genderOf("en-us-x-iom-local"))
        assertEquals(VoiceGender.FEMALE, TtsVoices.genderOf("en-us-x-sfg-local"))
        assertEquals(VoiceGender.MALE, TtsVoices.genderOf("cmn-cn-x-ccd-local"))
        assertEquals(VoiceGender.MALE, TtsVoices.genderOf("en-gb-x-fis#male_2-local"))
        assertEquals(VoiceGender.FEMALE, TtsVoices.genderOf("en-gb-x-rjs#female_1-local"))
    }

    @Test fun unknownNames() {
        assertNull(TtsVoices.genderOf("ja-JP-language"))
        assertNull(TtsVoices.genderOf("ko-kr-x-kob-local"))
        assertNull(TtsVoices.genderOf("honor-ja-voice"))
    }
}

class ModelProgressTest {
    private val mb = 1_000_000L

    @Test fun readyWhenEveryFileIsReady() {
        val s = ModelProgress.aggregate(listOf(FileProgress(FileStage.READY, 3 * mb), FileProgress(FileStage.READY, 5 * mb)))
        assertEquals(ModelStatus.Ready(8 * mb), s)
    }

    @Test fun queuedFilesWithoutSizeStillCount() {
        // 5ファイルのうち2つが終わり、1つが進行中、2つは順番待ち（大きさがまだ分からない）
        val s = ModelProgress.aggregate(
            listOf(
                FileProgress(FileStage.READY, 3 * mb, 3 * mb, 3 * mb),
                FileProgress(FileStage.READY, 1 * mb, 1 * mb, 1 * mb),
                FileProgress(FileStage.RUNNING, 186 * mb, 372 * mb, 372 * mb),
                FileProgress(FileStage.QUEUED, approxBytes = 143 * mb),
                FileProgress(FileStage.QUEUED, approxBytes = 1 * mb),
            )
        )
        s as ModelStatus.Downloading
        assertEquals(190f / 520f, s.fraction, 0.01f)
        assertNull(s.note)
    }

    @Test fun waitingReasonsAreShown() {
        val wifi = ModelProgress.aggregate(listOf(FileProgress(FileStage.WAITING_WIFI, approxBytes = 1), FileProgress(FileStage.QUEUED, approxBytes = 1)))
        assertEquals("Wi-Fi を待っています", (wifi as ModelStatus.Downloading).note)
        val queued = ModelProgress.aggregate(listOf(FileProgress(FileStage.QUEUED, approxBytes = 1), FileProgress(FileStage.READY, 1, 1, 1)))
        assertEquals("順番を待っています", (queued as ModelStatus.Downloading).note)
    }

    @Test fun failureAndAbsence() {
        val f = ModelProgress.aggregate(listOf(FileProgress(FileStage.READY, 1), FileProgress(FileStage.FAILED, failure = 1006)))
        assertEquals(ModelStatus.Failed("端末の空きが足りません"), f)
        assertEquals("配布元が HTTP 404 を返しました", ModelProgress.failureText(404))
        assertEquals(ModelStatus.Absent, ModelProgress.aggregate(listOf(FileProgress(FileStage.READY, 1), FileProgress(FileStage.ABSENT))))
        assertEquals(ModelStatus.Absent, ModelProgress.aggregate(emptyList()))
    }
}

class ModelChoiceTest {
    @Test fun keepsTheChosenOneWhenReady() = assertEquals("0.8b", ModelChoice.pick("0.8b", listOf("0.8b", "2b")) { true })
    @Test fun fallsBackWhileTheChosenOneDownloads() = assertEquals("0.8b", ModelChoice.pick("2b", listOf("0.8b", "2b")) { it == "0.8b" })
    @Test fun nothingReady() = assertNull(ModelChoice.pick("2b", listOf("0.8b", "2b")) { false })
}

class AutoVolumeTest {
    private fun tone(amp: Float, n: Int = 512) = FloatArray(n) { (amp * kotlin.math.sin(it * 0.3)).toFloat() }

    @Test fun meterIgnoresSpeechAndUsesTheMedian() {
        val m = NoiseMeter()
        repeat(10) { m.feed(tone(0.01f), ignore = false) }
        assertNull(m.levelDb) // まだ少なすぎる
        repeat(40) { m.feed(tone(0.01f), ignore = false) }
        repeat(100) { m.feed(tone(0.9f), ignore = true) } // 話し声・読み上げは数えない
        m.feed(tone(0.9f), ignore = false) // 物音ひとつ
        val db = assertNotNull(m.levelDb)
        assertTrue(db in -47f..-40f, "$db") // 0.01 の正弦波 ≒ -43 dBFS
    }

    @Test fun boostFollowsNoiseAndStrength() {
        assertEquals(0f, AutoVolume.boostDb(null, 100))
        assertEquals(0f, AutoVolume.boostDb(-70f, 100))
        assertEquals(6f, AutoVolume.boostDb(-45f, 100), 0.01f)
        assertEquals(12f, AutoVolume.boostDb(-20f, 100), 0.01f)
        assertEquals(6f, AutoVolume.boostDb(-20f, 50), 0.01f)
        assertEquals(0f, AutoVolume.boostDb(-20f, 0))
    }

    @Test fun manualAndAutoCombine() {
        assertEquals(0f, AutoVolume.totalDb(100, 0f), 0.01f)
        assertEquals(-6.02f, AutoVolume.totalDb(50, 0f), 0.05f)
        assertEquals(0f, AutoVolume.totalDb(50, 6.02f), 0.05f) // うるさいと半分の音量が元の大きさまで戻る
        assertEquals(12f, AutoVolume.totalDb(200, 12f), 0.01f) // 上限
        assertTrue(AutoVolume.totalDb(0, 12f) < -100f) // 0% は自動でも鳴らさない
        assertEquals(1f to 600, AutoVolume.split(6f))
        val (v, mb) = AutoVolume.split(-6.02f)
        assertEquals(0.5f, v, 0.01f); assertEquals(0, mb)
    }
}

class OwnLanguageTest {
    @Test
    fun japaneseTextLooksJapanese() {
        assertEquals(true, OwnLanguage.looksLike("今日はいい天気ですね。", "ja"))
        // 仮名のない文は中国語と区別できないので、日本語とはみなさない
        assertEquals(false, OwnLanguage.looksLike("了解。", "ja"))
        assertEquals(true, OwnLanguage.looksLike("それはiPhoneの話？", "ja"))
    }

    @Test
    fun englishOrRomajiIsNotJapanese() {
        assertEquals(false, OwnLanguage.looksLike("Thank you very much.", "ja"))
        assertEquals(false, OwnLanguage.looksLike("arigatou gozaimasu", "ja"))
    }

    @Test
    fun noLettersCannotTell() {
        assertEquals(null, OwnLanguage.looksLike("123。！", "ja"))
        assertEquals(null, OwnLanguage.looksLike("", "ja"))
    }

    @Test
    fun chineseNeedsNoKana() {
        assertEquals(true, OwnLanguage.looksLike("我们走吧", "zh"))
        assertEquals(false, OwnLanguage.looksLike("行きましょう", "zh"))
    }

    @Test
    fun otherScripts() {
        assertEquals(true, OwnLanguage.looksLike("안녕하세요", "ko"))
        assertEquals(true, OwnLanguage.looksLike("Bonjour à tous", "fr"))
        assertEquals(false, OwnLanguage.looksLike("こんにちは", "en"))
    }

    @Test
    fun skipJapaneseTranscriptsWhileTranslatingEnglish() {
        // 実機の記録から: 英語を指定していても、日本語で話すと日本語の文字で出る
        assertTrue(OwnLanguage.shouldSkip("Soんな感じなんだね。", "ja", "en"))
        assertTrue(OwnLanguage.shouldSkip("Copy, 作ってもらった気がするんだけど、", "ja", "en"))
        assertTrue(OwnLanguage.shouldSkip("やっぱり意外と日本語として読み取られてる気がするな書き残しの状態ですでに", "ja", "en"))
        assertFalse(OwnLanguage.shouldSkip("Mike Test.", "ja", "en"))
        assertFalse(OwnLanguage.shouldSkip("Close Due It.", "ja", "en"))
        assertFalse(OwnLanguage.shouldSkip("", "ja", "en"))
    }

    @Test
    fun neverSkipWhenScriptsCannotTellTheLanguagesApart() {
        // 中国語を日本語に訳すとき、中国語の文は飛ばさない
        assertFalse(OwnLanguage.shouldSkip("我们走吧", "ja", "zh"))
        // 英語をフランス語に訳すときは、文字では分けられないので飛ばさない
        assertFalse(OwnLanguage.shouldSkip("Bonjour à tous", "fr", "en"))
        assertFalse(OwnLanguage.shouldSkip("そうですね", "ja", "ja"))
    }
}
