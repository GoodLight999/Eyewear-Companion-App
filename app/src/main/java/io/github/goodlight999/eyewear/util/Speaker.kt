package io.github.goodlight999.eyewear.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.github.goodlight999.eyewear.core.SpeechText
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * 読み上げ。メディア音声として流すので、メガネには A2DP（音楽と同じ経路）で届く。
 * 通話用経路（SCO）を開かないぶん、メガネの電池が長持ちする。
 */
class Speaker(context: Context) {
    private var ready = false
    private val pending = AtomicInteger(0)
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
    }
    private val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 60) }.getOrNull()

    var onIdle: (() -> Unit)? = null

    init {
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (pending.decrementAndGet() <= 0) { pending.set(0); onIdle?.invoke() } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { onDone(id) }
        })
    }

    val speaking: Boolean get() = pending.get() > 0

    fun speak(text: String, langTag: String, flush: Boolean = false) {
        if (!ready || text.isBlank()) return
        tts.language = Locale.forLanguageTag(ttsLocale(langTag))
        val parts = SpeechText.chunks(text)
        parts.forEachIndexed { i, part ->
            val mode = if (flush && i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            pending.incrementAndGet()
            tts.speak(part, mode, null, "u${System.nanoTime()}")
        }
    }

    fun stop() { tts.stop(); pending.set(0) }

    /** 聞き取り開始の合図（短い音）。 */
    fun beep() { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 120) }

    fun beepDone() { tone?.startTone(ToneGenerator.TONE_PROP_ACK, 150) }

    fun release() { tts.shutdown(); tone?.release() }

    private fun ttsLocale(plamo: String) = when (plamo) {
        "zh-hans" -> "zh-CN"
        "zh-hant" -> "zh-TW"
        else -> plamo
    }
}
