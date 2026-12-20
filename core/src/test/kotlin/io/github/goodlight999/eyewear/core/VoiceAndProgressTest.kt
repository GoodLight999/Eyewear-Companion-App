package io.github.goodlight999.eyewear.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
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
