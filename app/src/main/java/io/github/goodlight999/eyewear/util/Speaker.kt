package io.github.goodlight999.eyewear.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.github.goodlight999.eyewear.core.SpeechText
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 読み上げ。メディア音声として流すので、メガネには A2DP（音楽と同じ経路）で届く。
 * 通話用経路（SCO）を開かないぶん、メガネの電池が長持ちする。
 */
class Speaker(context: Context) {
    @Volatile private var ready = false
    private val pending = ConcurrentHashMap.newKeySet<String>()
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
            override fun onDone(id: String?) { if (id != null && pending.remove(id) && pending.isEmpty()) onIdle?.invoke() }
            override fun onStop(id: String?, interrupted: Boolean) = onDone(id)
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { onDone(id) }
        })
    }

    val speaking: Boolean get() = pending.isNotEmpty()

    @Synchronized fun speak(text: String, langTag: String, flush: Boolean = false) {
        if (!ready || text.isBlank()) return
        tts.language = Locale.forLanguageTag(ttsLocale(langTag))
        val parts = SpeechText.chunks(text)
        if (flush) pending.clear()
        parts.forEachIndexed { i, part ->
            val mode = if (flush && i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val id = java.util.UUID.randomUUID().toString()
            pending.add(id)
            if (tts.speak(part, mode, null, id) == TextToSpeech.ERROR) pending.remove(id)
        }
    }

    @Synchronized fun stop() { tts.stop(); pending.clear() }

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
