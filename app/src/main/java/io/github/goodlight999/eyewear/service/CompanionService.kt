package io.github.goodlight999.eyewear.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import io.github.goodlight999.eyewear.AppState
import io.github.goodlight999.eyewear.EyewearApp
import io.github.goodlight999.eyewear.MicSource
import io.github.goodlight999.eyewear.Mode
import io.github.goodlight999.eyewear.R
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.agent.AgentDispatcher
import io.github.goodlight999.eyewear.asr.CohereAsr
import io.github.goodlight999.eyewear.asr.SpeechSegmenter
import io.github.goodlight999.eyewear.audio.AudioCapture
import io.github.goodlight999.eyewear.bt.HeadsetLink
import io.github.goodlight999.eyewear.core.AgentRouter
import io.github.goodlight999.eyewear.core.Languages
import io.github.goodlight999.eyewear.core.RoutedCommand
import io.github.goodlight999.eyewear.core.SpeechText
import io.github.goodlight999.eyewear.model.ModelCatalog
import io.github.goodlight999.eyewear.model.ModelManager
import io.github.goodlight999.eyewear.translate.PlamoTranslator
import io.github.goodlight999.eyewear.ui.MainActivity
import io.github.goodlight999.eyewear.util.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 常駐サービス。翻訳（相手の声 → 訳を読み上げ）とエージェント（自分の声 → 各社の AI）を受け持つ。
 *
 * 省電力の考え方:
 * - 無音のあいだは音量ゲートで VAD も書き起こしも動かさない
 * - 読み上げは音楽と同じ経路（A2DP）。メガネのマイク（通話用経路）はエージェントに話す数秒だけ開く
 * - 大きいモデル（エージェント用の書き起こし）は使わなくなったら外す
 * - CPU だけで動かす（GPU/NPU は起こさない）
 */
class CompanionService : LifecycleService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var settings: Settings
    private lateinit var models: ModelManager
    private lateinit var speaker: Speaker
    private lateinit var dispatcher: AgentDispatcher
    private val router = AgentRouter()
    private lateinit var headset: HeadsetLink
    private var session: MediaSessionCompat? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // 翻訳
    private var translateCapture: AudioCapture? = null
    private var translateJob: Job? = null
    private var workerJob: Job? = null
    private var segments = newSegmentChannel()
    private var translateAsr: CohereAsr? = null
    private var translator: PlamoTranslator? = null
    private var translatorId: String? = null

    // エージェント
    private var agentAsr: CohereAsr? = null
    private var agentAsrId: String? = null
    private var unloadJob: Job? = null
    private var agentJob: Job? = null
    private val modelLock = Mutex()

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        models = ModelManager(this)
        speaker = Speaker(this)
        dispatcher = AgentDispatcher(this, settings)
        headset = HeadsetLink(this)
        router.defaultTarget = settings.defaultTarget
        setupMediaSession()
        running = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        goForeground()
        when (intent?.action) {
            ACTION_TRANSLATE_START -> startTranslation()
            ACTION_TRANSLATE_STOP -> stopTranslation()
            ACTION_TRANSLATE_TOGGLE -> if (translateJob == null) startTranslation() else stopTranslation()
            ACTION_AGENT -> startAgent(fromHeadset = intent.getBooleanExtra(EXTRA_FROM_HEADSET, false))
            ACTION_SEND_TEXT -> {
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
                scope.launch { dispatchText(text) }
            }
            ACTION_QUIT -> { stopEverything(); stopSelf() }
            else -> {}
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopEverything()
        scope.cancel()
        session?.release()
        speaker.release()
        translateAsr?.release(); agentAsr?.release(); translator?.release()
        headset.release()
        running = null
        AppState.setMode(Mode.IDLE)
        super.onDestroy()
    }

    // ---------- 翻訳 ----------

    private fun newSegmentChannel() =
        Channel<FloatArray>(capacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private fun startTranslation() {
        if (translateJob != null) return
        AppState.setMode(Mode.TRANSLATING)
        acquireWakeLock()
        segments = newSegmentChannel()
        translateJob = scope.launch(Dispatchers.IO) {
            val ok = runCatching { ensureTranslateModels() }.onFailure {
                AppState.add("失敗", it.message ?: "モデルを読み込めませんでした")
            }.getOrDefault(false)
            if (!ok) { withContext(Dispatchers.Main) { stopTranslation() }; return@launch }
            val vadPath = models.file(ModelCatalog.VAD, "silero_vad.onnx").absolutePath
            val segmenter = SpeechSegmenter(vadPath, minSilenceSec = 0.5f, maxSpeechSec = CohereAsr.MAX_SECONDS)
            val cap = AudioCapture(this@CompanionService, headset)
            translateCapture = cap
            if (!cap.start(settings.translateMic, settings.glassesMicMethod, settings.glassesAddress)) {
                AppState.add("失敗", "マイクを開けませんでした")
                segmenter.release()
                withContext(Dispatchers.Main) { stopTranslation() }
                return@launch
            }
            if (settings.translateMic == MicSource.GLASSES) {
                AppState.add("マイク", if (cap.usingGlassesMic) "メガネ（${cap.methodUsed}）" else "メガネのマイクを開けず、スマホのマイクで聞いています")
            }
            AppState.setStatus("翻訳中: ${Languages.byPlamo(settings.sourceLang).label} → ${Languages.byPlamo(settings.targetLang).label}")
            startWorker()
            try {
                while (isActive) {
                    val frame = cap.read() ?: break
                    if (settings.muteWhileSpeaking && speaker.speaking) continue
                    for (seg in segmenter.accept(frame)) segments.trySend(seg)
                }
            } finally {
                cap.stop()
                segmenter.release()
            }
        }
    }

    private fun startWorker() {
        workerJob?.cancel()
        workerJob = scope.launch(Dispatchers.Default) {
            for (seg in segments) {
                val asr = translateAsr ?: continue
                val tr = translator ?: continue
                val src = runCatching { asr.transcribe(seg) }.getOrDefault("")
                if (src.isBlank()) continue
                AppState.add("原文", src)
                val out = runCatching {
                    tr.translate(
                        text = src,
                        sourceLang = settings.sourceLang,
                        targetLang = settings.targetLang,
                        form = settings.form,
                        historyTurns = settings.historyTurns,
                        glossary = settings.glossaryEntries(),
                        context = settings.context.ifBlank { null },
                    )
                }.getOrDefault("")
                if (out.isBlank()) continue
                AppState.add("訳", out)
                if (settings.speakTranslation && AppState.mode.value == Mode.TRANSLATING) {
                    speaker.speak(out, settings.targetLang)
                }
            }
        }
    }

    private fun stopTranslation() {
        translateCapture?.stop()
        translateJob?.cancel(); translateJob = null
        workerJob?.cancel(); workerJob = null
        segments.close()
        translator?.clearHistory()
        if (agentJob == null) {
            AppState.setMode(Mode.IDLE)
            AppState.setStatus("待機中")
            releaseWakeLock()
        }
    }

    private suspend fun ensureTranslateModels(): Boolean = modelLock.withLock {
        val vad = ModelCatalog.VAD
        val asrSpec = ModelCatalog.byId(settings.translateAsrModel) ?: ModelCatalog.COHERE_NANO
        val trSpec = ModelCatalog.byId(settings.translatorModel) ?: ModelCatalog.PLAMO_08B
        for (s in listOf(vad, asrSpec, trSpec)) {
            if (!models.isReady(s)) {
                AppState.add("失敗", "${s.label} がまだ端末にありません。モデル欄から取得してください")
                return false
            }
        }
        val lang = Languages.byPlamo(settings.sourceLang).cohere ?: "en"
        if (translateAsr == null || translateAsr?.lang != lang) {
            AppState.setStatus("書き起こしモデルを読み込み中")
            translateAsr?.release()
            translateAsr = CohereAsr(models.dir(asrSpec), lang, settings.asrThreads)
        }
        if (translator == null || translatorId != trSpec.id) {
            AppState.setStatus("翻訳モデルを読み込み中")
            translator?.release()
            val gguf = File(models.dir(trSpec), trSpec.files.first().name)
            translator = PlamoTranslator(gguf, settings.llmThreads)
            translatorId = trSpec.id
        }
        true
    }

    // ---------- エージェント ----------

    private fun startAgent(fromHeadset: Boolean = false) {
        if (agentJob != null) {
            // 聞き取り中にもう一度呼ばれたら取りやめ
            agentJob?.cancel(); agentJob = null
            speaker.beepDone()
            restoreAfterAgent()
            return
        }
        val wasTranslating = translateJob != null
        acquireWakeLock()
        agentJob = scope.launch(Dispatchers.IO) {
            try {
                // マイクを取り合わないよう、翻訳の録音はいったん止める
                translateCapture?.stop()
                translateJob?.cancel(); translateJob = null
                speaker.stop()
                AppState.setMode(Mode.AGENT_LISTENING)

                // メガネからの呼び出しには5秒以内に応える必要があるので、モデルを読む前にマイクを開く
                val cap = openAgentMic(settings.agentMic, fromHeadset) ?: return@launch
                var loaded: CohereAsr? = null
                val samples = try {
                    loaded = ensureAgentAsr() ?: return@launch
                    speaker.beep()
                    AppState.setStatus("聞いています")
                    listenOnce(cap)
                } finally {
                    cap.stop()
                }
                val asr = loaded ?: return@launch
                speaker.beepDone()
                if (samples.isEmpty()) { AppState.add("エージェント", "声が聞こえませんでした"); return@launch }

                AppState.setStatus("書き起こし中")
                val text = samples.joinToString(" ") { asr.transcribe(it) }.trim()
                scheduleAgentAsrUnload()
                if (text.isBlank()) { speaker.speak("聞き取れませんでした", "ja"); return@launch }
                AppState.add("指示", text)
                dispatch(router.route(text))
            } finally {
                agentJob = null
                withContext(NonCancellable + Dispatchers.Main) {
                    if (wasTranslating) startTranslation() else restoreAfterAgent()
                }
            }
        }
    }

    private suspend fun dispatchText(text: String) {
        if (text.isBlank()) return
        AppState.add("指示", text)
        dispatch(router.route(text))
        if (agentJob == null) AppState.setMode(if (translateJob != null) Mode.TRANSLATING else Mode.IDLE)
    }

    private suspend fun dispatch(cmd: RoutedCommand) {
        AppState.setMode(Mode.AGENT_WAITING)
        val outcome = dispatcher.send(cmd)
        val spoken = outcome.spoken ?: return
        if (settings.speakAgentReply) speaker.speak(SpeechText.forSpeech(spoken), "ja", flush = true)
    }

    private fun restoreAfterAgent() {
        if (translateJob == null) {
            AppState.setMode(Mode.IDLE)
            AppState.setStatus("待機中")
            releaseWakeLock()
        }
    }

    /** エージェント用にマイクを開く。メガネからの呼び出しでスマホのマイクを使うときは、設定に応じて応えだけ返す。 */
    private suspend fun openAgentMic(mic: MicSource, fromHeadset: Boolean): AudioCapture? {
        if (fromHeadset && mic == MicSource.PHONE && settings.ackHeadsetWithPhoneMic) {
            val ok = headset.acknowledge(settings.glassesAddress)
            if (!ok) AppState.add("メガネ", "呼び出しに応えられませんでした（次の呼び出しは5秒ほど待ちます）")
        }
        val cap = AudioCapture(this, headset)
        if (!cap.start(mic, settings.glassesMicMethod, settings.glassesAddress)) {
            if (mic == MicSource.GLASSES && cap.start(MicSource.PHONE)) {
                AppState.add("切替", "メガネのマイクを開けなかったので、スマホのマイクで聞きます")
                return cap
            }
            AppState.add("失敗", "マイクを開けませんでした")
            return null
        }
        if (mic == MicSource.GLASSES) {
            if (cap.usingGlassesMic) AppState.add("マイク", "メガネ（${cap.methodUsed}、${cap.scoOpenMs}ミリ秒で開きました）")
            else AppState.add("切替", "メガネのマイクが見つからず、スマホのマイクで聞いています")
        }
        return cap
    }

    /** 1回分の発話を録る。話し終えて約1秒黙ったら終わり。最初の8秒に声がなければ空。 */
    private suspend fun listenOnce(cap: AudioCapture): List<FloatArray> {
        val vadPath = models.file(ModelCatalog.VAD, "silero_vad.onnx").absolutePath
        val seg = SpeechSegmenter(vadPath, minSilenceSec = 0.9f, maxSpeechSec = CohereAsr.MAX_SECONDS)
        val out = mutableListOf<FloatArray>()
        val frameMs = 32
        var elapsed = 0
        var silentMs = 0
        try {
            while (true) {
                val f = cap.read() ?: break
                elapsed += frameMs
                out += seg.accept(f)
                silentMs = if (seg.inSpeech) 0 else silentMs + frameMs
                if (out.isEmpty() && !seg.inSpeech && elapsed > 8000) break
                if (out.isNotEmpty() && !seg.inSpeech && silentMs > 1200) break
                if (elapsed > 120_000) break
            }
        } finally {
            cap.stop()
            seg.release()
        }
        return out
    }

    private suspend fun ensureAgentAsr(): CohereAsr? = modelLock.withLock {
        unloadJob?.cancel()
        if (!models.isReady(ModelCatalog.VAD)) {
            AppState.add("失敗", "Silero VAD がまだ端末にありません"); speaker.speak("音声検出のモデルがありません", "ja"); return null
        }
        val wanted = ModelCatalog.byId(settings.agentAsrModel) ?: ModelCatalog.COHERE_2B
        val spec = when {
            models.isReady(wanted) -> wanted
            models.isReady(ModelCatalog.COHERE_NANO) -> ModelCatalog.COHERE_NANO
            else -> null
        } ?: run {
            AppState.add("失敗", "書き起こしモデルがまだ端末にありません"); speaker.speak("書き起こしのモデルがありません", "ja"); return null
        }
        // 翻訳用と同じモデル・同じ言語なら使い回す
        val t = translateAsr
        if (spec.id == settings.translateAsrModel && t != null && t.lang == "ja") return t
        if (agentAsr == null || agentAsrId != spec.id) {
            AppState.setStatus("書き起こしモデルを読み込み中")
            agentAsr?.release()
            agentAsr = CohereAsr(models.dir(spec), "ja", settings.asrThreads)
            agentAsrId = spec.id
        }
        agentAsr
    }

    private fun scheduleAgentAsrUnload() {
        val min = settings.unloadAgentAsrAfterMin
        if (min <= 0) return
        unloadJob?.cancel()
        unloadJob = scope.launch {
            delay(min * 60_000L)
            modelLock.withLock {
                agentAsr?.release(); agentAsr = null; agentAsrId = null
            }
            AppState.add("省電力", "エージェント用の書き起こしモデルを外しました")
        }
    }

    // ---------- 共通 ----------

    private fun stopEverything() {
        agentJob?.cancel(); agentJob = null
        stopTranslation()
        speaker.stop()
        releaseWakeLock()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Eyewear:companion").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun setupMediaSession() {
        val s = MediaSessionCompat(this, "EyewearCompanion")
        s.setCallback(object : MediaSessionCompat.Callback() {
            override fun onMediaButtonEvent(mediaButtonEvent: Intent): Boolean {
                val ev = IntentCompat.getParcelableExtra(mediaButtonEvent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    ?: return false
                if (AppState.inputTest.value) {
                    val act = if (ev.action == KeyEvent.ACTION_DOWN) "押した" else "離した"
                    AppState.recordInput("メディアボタン", "${KeyEvent.keyCodeToString(ev.keyCode)}（$act）")
                    return true
                }
                if (!settings.mediaButtonForAgent) return false
                if (ev.action != KeyEvent.ACTION_DOWN) return true
                when (ev.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK,
                    KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> { startAgent(); return true }
                    KeyEvent.KEYCODE_MEDIA_NEXT -> {
                        if (translateJob == null) startTranslation() else stopTranslation(); return true
                    }
                }
                return false
            }
        })
        s.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT)
                .setState(PlaybackStateCompat.STATE_PAUSED, 0, 1f)
                .build()
        )
        s.isActive = settings.mediaButtonForAgent
        session = s
        // 診断画面の入力テスト中だけ、メディアボタンを受け取れるようにする
        scope.launch {
            AppState.inputTest.collect { withContext(Dispatchers.Main) { refreshMediaSession() } }
        }
    }

    fun refreshMediaSession() {
        session?.isActive = settings.mediaButtonForAgent || AppState.inputTest.value
    }

    private fun goForeground() {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        fun action(a: String, req: Int) = PendingIntent.getService(
            this, req, Intent(this, CompanionService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE,
        )
        val n: Notification = NotificationCompat.Builder(this, EyewearApp.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Eyewear Companion")
            .setContentText(AppState.status.value.ifBlank { "待機中" })
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, "翻訳", action(ACTION_TRANSLATE_TOGGLE, 1))
            .addAction(0, "エージェント", action(ACTION_AGENT, 2))
            .addAction(0, "終了", action(ACTION_QUIT, 3))
            .build()
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, n,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
    }

    companion object {
        const val ACTION_TRANSLATE_START = "translate_start"
        const val ACTION_TRANSLATE_STOP = "translate_stop"
        const val ACTION_TRANSLATE_TOGGLE = "translate_toggle"
        const val ACTION_AGENT = "agent"
        const val ACTION_SEND_TEXT = "send_text"
        const val ACTION_QUIT = "quit"
        const val EXTRA_TEXT = "text"
        const val EXTRA_FROM_HEADSET = "from_headset"
        private const val NOTIFICATION_ID = 1

        @Volatile var running: CompanionService? = null
            private set

        fun send(context: Context, action: String, text: String? = null, fromHeadset: Boolean = false) {
            val i = Intent(context, CompanionService::class.java).setAction(action)
            if (text != null) i.putExtra(EXTRA_TEXT, text)
            if (fromHeadset) i.putExtra(EXTRA_FROM_HEADSET, true)
            context.startForegroundService(i)
        }
    }
}
