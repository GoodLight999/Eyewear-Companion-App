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
import io.github.goodlight999.eyewear.core.TtsPacer
import io.github.goodlight999.eyewear.core.TtsVoices
import io.github.goodlight999.eyewear.core.VoiceGender
import android.os.SystemClock
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 読み上げ。ふだんはメディア音声として A2DP（音楽と同じ経路）で流し、音量ボタンのメディア音量で上下する。
 * 翻訳中は [callRoute] を true にして通話の経路（HFP）で流す。マイクと同じ通話になるので、
 * メガネと端末のエコーキャンセルが効き、読み上げ中も相手の声を聞き取れる（音は電話並み、音量は通話音量）。
 *
 * 大きさ: [levelDb] が 0 以下なら読み上げ自体の音量（0〜1）を下げ、0 を超えるぶんは
 * 読み上げ専用の音声セッションに LoudnessEnhancer をかけて持ち上げる（端末のメディア音量に上乗せ）。
 * 速さ: [speak] の rate（1 が標準）。翻訳の読み上げでは、読み上げ待ちの文が溜まったら maxRate に一気に切り替えて追いつき、
 * 追いついたら rate に一気に戻す（文の区切りで切り替える。途中の速さは使わない。[TtsPacer]）。
 * 声: [gender] を渡すと、その言語の声のうち性別が分かっているものから選ぶ。
 * 分かる声がなければ、標準の声の高さ（ピッチ）を少し変えて近づける。
 */
class Speaker(
    context: Context,
    /** 読み上げ側（TextToSpeech）を触るスレッド。試験では同じスレッドで動かす。 */
    private val worker: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "speaker").apply { isDaemon = true } },
    private val levelDb: () -> Float = { 0f },
) {
    // 読み上げ側（TextToSpeech）と順番待ち（pacer）は [worker] の1本のスレッドだけで触る。
    // 呼び出し側（マイクの読み取りなど）は鍵を待たずに戻り、[speaking] も鍵なしで読める。
    @Volatile private var ready = false
    private val releasing = AtomicBoolean(false)
    private val released: Boolean get() = releasing.get()
    @Volatile private var busy = false
    /** [speak] から [worker] へ渡して、まだ順番待ちに入っていない読み上げの数。 */
    private val handing = AtomicInteger()
    private class Voicing(val locale: Locale, val gender: VoiceGender?)
    private val pacer = TtsPacer({ item, rate, flush -> submit(item, rate, flush) }).also { p ->
        p.onIdle = { busy = false; onIdle?.invoke() }
    }
    /** 言語と性別ごとに選んだ声（毎文ごとに声の一覧を読まないように）。 */
    private val voiceCache = HashMap<String, Voice?>()
    private val audio = context.applicationContext.getSystemService(AudioManager::class.java)
    private val session = runCatching { audio.generateAudioSessionId() }.getOrDefault(AudioManager.ERROR)
    private var boost: LoudnessEnhancer? = null
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
    }
    private val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 60) }.getOrNull()

    /** すべて読み終わって静かになったとき（[worker] のスレッドで呼ぶ）。 */
    var onIdle: (() -> Unit)? = null

    /** 最後に選んだ声（診断と記録用）。 */
    @Volatile var lastVoice: String? = null
        private set

    /** true なら通話の経路（翻訳中にマイクと同じ通話へ流す）、false ならメディア音声。 */
    @Volatile var callRoute: Boolean = false
        set(v) {
            if (field == v) return
            field = v
            onWorker { applyRoute() }
        }

    private fun applyRoute() {
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(if (callRoute) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
    }

    /** [worker] で [block] を動かす。止めたあと（[release] のあと）は何もしない。 */
    private fun onWorker(block: () -> Unit) {
        if (released) return
        runCatching {
            worker.execute {
                if (!released) {
                    runCatching(block)
                    busy = pacer.busy
                }
            }
        }
    }

    init {
        onWorker { applyRoute() }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                if (id == null) return
                val now = SystemClock.elapsedRealtime()
                onWorker { pacer.onStart(id, now) }
            }
            override fun onDone(id: String?) { finished(id, true) }
            override fun onStop(id: String?, interrupted: Boolean) = finished(id, false)
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { finished(id, false) }
        })
    }

    private fun finished(id: String?, completed: Boolean) {
        if (id == null) return
        val now = SystemClock.elapsedRealtime()
        onWorker { pacer.onDone(id, now, completed) }
    }

    /** 読み上げ中か、読み上げ待ちがある（鍵なしで読める）。 */
    val speaking: Boolean get() = !released && (busy || handing.get() > 0)

    /**
     * [text] を読み上げる。[maxRate] が [rate] より速ければ、読み上げ待ちが溜まったときに [maxRate] へ切り替えて追いつく
     * （このときは文ごとに分けて読む）。[flush] なら、いま読んでいるものと待っているものを捨てて読む。
     */
    fun speak(
        text: String,
        langTag: String,
        flush: Boolean = false,
        gender: VoiceGender? = null,
        rate: Float = 1f,
        maxRate: Float = rate,
    ) {
        if (!ready || released || text.isBlank()) return
        val locale = Locale.forLanguageTag(ttsLocale(langTag))
        val parts = if (maxRate > rate) SpeechText.sentences(text) else SpeechText.chunks(text)
        if (parts.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        handing.incrementAndGet()
        val task = Runnable {
            try {
                if (!released) {
                    runCatching { pacer.add(parts, langTag, rate, maxRate, now, flush, Voicing(locale, gender)) }
                    busy = pacer.busy
                }
            } finally {
                handing.decrementAndGet()
            }
        }
        if (runCatching { worker.execute(task) }.isFailure) handing.decrementAndGet()
    }

    /** [TtsPacer] から呼ばれる（[worker] のスレッド）。読み上げ側に1文を渡す。 */
    private fun submit(item: TtsPacer.Item, rate: Float, flush: Boolean): Boolean {
        val v = item.extra as Voicing
        tts.language = v.locale
        chooseVoice(v.locale, v.gender)
        tts.setSpeechRate(rate.coerceIn(0.3f, 3f))
        val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        return tts.speak(item.text, mode, params(), item.id) != TextToSpeech.ERROR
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
        val key = "${locale.toLanguageTag()}/$gender"
        val pick = if (voiceCache.containsKey(key)) voiceCache[key] else
            pickVoice(runCatching { tts.voices }.getOrNull().orEmpty(), locale, default, gender).also { voiceCache[key] = it }
        if (pick != null) {
            tts.voice = pick
            tts.setPitch(1f)
        } else {
            // 性別の分かる声がない（他社のエンジンなど）: 標準の声の高さだけ変える
            tts.setPitch(if (gender == VoiceGender.MALE) 0.8f else 1.15f)
        }
        lastVoice = (pick ?: tts.voice)?.name
    }

    fun stop() {
        busy = false
        onWorker { pacer.clear(); tts.stop() }
    }

    /** 聞き取り開始の合図（短い音）。 */
    fun beep() { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 120) }

    fun beepDone() { tone?.startTone(ToneGenerator.TONE_PROP_ACK, 150) }

    /** 片づける。待っている読み上げは捨て、そのあとの [speak] や知らせは何もしない。 */
    fun release() {
        if (!releasing.compareAndSet(false, true)) return
        busy = false
        val last = Runnable {
            pacer.clear()
            runCatching { tts.stop() }
            runCatching { tts.shutdown() }
            runCatching { boost?.release() }
            boost = null
            tone?.release()
            (worker as? ExecutorService)?.shutdown()
        }
        // [worker] で、先に積まれた仕事のあとに片づける（読み上げ側を触るのは [worker] だけ）
        if (runCatching { worker.execute(last) }.isFailure) last.run()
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
