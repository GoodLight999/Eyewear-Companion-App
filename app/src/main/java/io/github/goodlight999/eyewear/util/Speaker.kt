package io.github.goodlight999.eyewear.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import io.github.goodlight999.eyewear.core.AutoVolume
import io.github.goodlight999.eyewear.core.SpeechText
import io.github.goodlight999.eyewear.core.TtsVoices
import io.github.goodlight999.eyewear.core.VoiceGender
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 読み上げ。ふだんはメディア音声として A2DP（音楽と同じ経路）で流し、音量ボタンのメディア音量で上下する。
 * 翻訳中は [callRoute] を true にして通話の経路（HFP）で流す。マイクと同じ通話になるので、
 * メガネと端末のエコーキャンセルが効き、読み上げ中も相手の声を聞き取れる（音は電話並み、音量は通話音量）。
 *
 * 大きさ: [levelDb] が 0 以下なら読み上げ自体の音量（0〜1）を下げ、0 を超えるぶんは
 * 読み上げ専用の音声セッションに LoudnessEnhancer をかけて持ち上げる（端末のメディア音量に上乗せ）。
 * 速さ: [speak] の rate（1 が標準）。
 * 声: [gender] を渡すと、その言語の声のうち性別が分かっているものから選ぶ。
 * 分かる声がなければ、標準の声の高さ（ピッチ）を少し変えて近づける。
 */
class Speaker(context: Context, private val levelDb: () -> Float = { 0f }) {
    @Volatile private var ready = false
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val audio = context.applicationContext.getSystemService(AudioManager::class.java)
    private val session = runCatching { audio.generateAudioSessionId() }.getOrDefault(AudioManager.ERROR)
    private var boost: LoudnessEnhancer? = null
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
    }
    private val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 60) }.getOrNull()

    var onIdle: (() -> Unit)? = null

    /** 最後に選んだ声（診断と記録用）。 */
    @Volatile var lastVoice: String? = null
        private set

    /** true なら通話の経路（翻訳中にマイクと同じ通話へ流す）、false ならメディア音声。 */
    @Volatile var callRoute: Boolean = false
        @Synchronized set(v) {
            if (field == v) return
            field = v
            applyRoute()
        }

    private fun applyRoute() {
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(if (callRoute) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
    }

    init {
        applyRoute()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (id != null && pending.remove(id) && pending.isEmpty()) onIdle?.invoke() }
            override fun onStop(id: String?, interrupted: Boolean) = onDone(id)
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { onDone(id) }
        })
    }

    val speaking: Boolean get() = pending.isNotEmpty()

    @Synchronized fun speak(text: String, langTag: String, flush: Boolean = false, gender: VoiceGender? = null, rate: Float = 1f) {
        if (!ready || text.isBlank()) return
        val locale = Locale.forLanguageTag(ttsLocale(langTag))
        tts.language = locale
        chooseVoice(locale, gender)
        tts.setSpeechRate(rate.coerceIn(0.3f, 3f))
        val params = params()
        val parts = SpeechText.chunks(text)
        if (flush) pending.clear()
        parts.forEachIndexed { i, part ->
            val mode = if (flush && i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val id = java.util.UUID.randomUUID().toString()
            pending.add(id)
            if (tts.speak(part, mode, params, id) == TextToSpeech.ERROR) pending.remove(id)
        }
    }

    private fun params(): Bundle {
        val (volume, gainMb) = AutoVolume.split(levelDb())
        val b = Bundle()
        b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume)
        if (session != AudioManager.ERROR) {
            b.putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, session)
            runCatching {
                val e = boost ?: LoudnessEnhancer(session).also { boost = it }
                e.setTargetGain(gainMb)
                e.enabled = gainMb > 0
            }
        }
        return b
    }

    private fun chooseVoice(locale: Locale, gender: VoiceGender?) {
        val default = runCatching { tts.defaultVoice }.getOrNull()
        if (gender == null) {
            // setLanguage でその言語の標準の声に戻っている
            tts.setPitch(1f)
            lastVoice = tts.voice?.name
            return
        }
        val pick = pickVoice(runCatching { tts.voices }.getOrNull().orEmpty(), locale, default, gender)
        if (pick != null) {
            tts.voice = pick
            tts.setPitch(1f)
        } else {
            // 性別の分かる声がない（他社のエンジンなど）: 標準の声の高さだけ変える
            tts.setPitch(if (gender == VoiceGender.MALE) 0.8f else 1.15f)
        }
        lastVoice = (pick ?: tts.voice)?.name
    }

    @Synchronized fun stop() { tts.stop(); pending.clear() }

    /** 聞き取り開始の合図（短い音）。 */
    fun beep() { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 120) }

    fun beepDone() { tone?.startTone(ToneGenerator.TONE_PROP_ACK, 150) }

    fun release() {
        tts.shutdown(); tone?.release()
        runCatching { boost?.release() }
    }

    private fun ttsLocale(plamo: String) = when (plamo) {
        "zh-hans" -> "zh-CN"
        "zh-hant" -> "zh-TW"
        else -> plamo
    }

    companion object {
        const val MAX_VOLUME = 200
        const val MIN_RATE = 50
        const val MAX_RATE = 250

        private fun lang(l: Locale) = when (l.language) { "cmn" -> "zh"; else -> l.language }

        /**
         * 同じ言語の、端末に入っている声から [gender] のものを選ぶ。
         * 国（地域）は、指定があればそれ、なければ標準の声と同じものを優先する。通信が要る声は使わない。
         */
        fun pickVoice(voices: Collection<Voice>, want: Locale, default: Voice?, gender: VoiceGender): Voice? {
            val country = want.country.ifEmpty { default?.locale?.country.orEmpty() }
            // 翻訳は通信なしで使うので、通信が要る声は選ばない（なければ標準の声の高さを変える）
            val candidates = voices.filter { v ->
                lang(v.locale) == lang(want) &&
                    !v.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features.orEmpty() &&
                    TtsVoices.genderOf(v.name) == gender
            }
            return candidates.sortedWith(
                compareBy<Voice>(
                    { if (country.isNotEmpty() && !it.locale.country.equals(country, true)) 1 else 0 },
                    { -it.quality },
                    { it.name },
                )
            ).firstOrNull()
        }
    }
}
