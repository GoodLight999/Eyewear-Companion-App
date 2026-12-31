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
import io.github.goodlight999.eyewear.agent.AppHandoff
import io.github.goodlight999.eyewear.TranslateEngine
import io.github.goodlight999.eyewear.VoiceMode
import io.github.goodlight999.eyewear.core.online.FailKind
import io.github.goodlight999.eyewear.core.online.LiveEvent
import io.github.goodlight999.eyewear.core.online.OnlineTier
import io.github.goodlight999.eyewear.core.online.OnlineTranslator
import io.github.goodlight999.eyewear.core.online.OnlineUsage
import io.github.goodlight999.eyewear.core.online.TranscriptJoiner
import io.github.goodlight999.eyewear.core.online.WebSocketLink
import io.github.goodlight999.eyewear.core.online.OnlineProvider
import io.github.goodlight999.eyewear.online.OnlinePlan
import io.github.goodlight999.eyewear.online.OnlinePlayer
import io.github.goodlight999.eyewear.agent.AgentDispatcher
import io.github.goodlight999.eyewear.asr.CohereAsr
import io.github.goodlight999.eyewear.asr.SpeechSegmenter
import io.github.goodlight999.eyewear.audio.AudioCapture
import io.github.goodlight999.eyewear.bt.HeadsetLink
import io.github.goodlight999.eyewear.core.AgentRouter
import io.github.goodlight999.eyewear.core.Languages
import io.github.goodlight999.eyewear.core.OwnLanguage
import io.github.goodlight999.eyewear.core.RoutedCommand
import io.github.goodlight999.eyewear.core.SpeechText
import io.github.goodlight999.eyewear.model.ModelCatalog
import io.github.goodlight999.eyewear.model.ModelSpec
import io.github.goodlight999.eyewear.core.ModelChoice
import io.github.goodlight999.eyewear.core.ModelStatus
import io.github.goodlight999.eyewear.core.SpeakerVoiceGuess
import io.github.goodlight999.eyewear.asr.VoiceGenderEstimator
import io.github.goodlight999.eyewear.core.VoiceGender
import io.github.goodlight999.eyewear.core.VoicePitch
import io.github.goodlight999.eyewear.model.ModelManager
import io.github.goodlight999.eyewear.translate.PlamoTranslator
import io.github.goodlight999.eyewear.ui.MainActivity
import io.github.goodlight999.eyewear.util.Loudness
import io.github.goodlight999.eyewear.util.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 常駐サービス。翻訳（相手の声 → 訳を読み上げ）とエージェント（自分の声 → 各社の AI）を受け持つ。
 *
 * 省電力の考え方:
 * - 無音のあいだは音量ゲートで VAD も書き起こしも動かさない
 * - 翻訳中は聞き取りと読み上げを同じ通話の経路（HFP）で回す。エージェントはメガネのマイクを話す数秒だけ開く
 * - オンライン翻訳では、端末の大きいモデルを読み込まず、話し声のあいだだけ音を送る
 * - 大きいモデルは使わなくなったら外す（エージェント用の書き起こしは決めた分数のあと、翻訳のモデルは翻訳を止めたとき）
 * - CPU だけで動かす（GPU/NPU は起こさない）
 */
class CompanionService : LifecycleService() {
    private val lifetime = SupervisorJob()
    private val scope = CoroutineScope(lifetime + Dispatchers.Default)
    // ジョブの切替はメインスレッドで決め、前回の録音・推論が終わるまで次を開始しない。
    private val sessionLock = Mutex()
    // マイクだけの鍵。翻訳の書き起こしが残っていても、録音を閉じた時点でエージェントがマイクを開けるようにする。
    private val micLock = Mutex()
    private var translationRequested = false
    private lateinit var settings: Settings
    private lateinit var models: ModelManager
    private lateinit var speaker: Speaker
    private lateinit var dispatcher: AgentDispatcher
    private val router = AgentRouter()
    private lateinit var headset: HeadsetLink
    private var session: MediaSessionCompat? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // 翻訳
    private var translateJob: Job? = null
    private var translateAsrId: String? = null
    private var translateAsr: CohereAsr? = null
    @Volatile private var translator: PlamoTranslator? = null
    /** 読み上げの声の男女を見分ける（「話している人の声に合わせる」でモデルがあるときだけ読み込む）。 */
    private var voiceGender: VoiceGenderEstimator? = null
    /** 声の男女を見分けるモデルがないことを知らせた（アプリを起動しているあいだに1回だけ）。 */
    private var voiceModelNoticeShown = false
    private var translatorId: String? = null
    private val voiceGuess = SpeakerVoiceGuess()
    /** 声の男女の計算を1つずつ動かす（モデルを同時に2か所から使わない）。 */
    private val voiceDispatcher = Dispatchers.Default.limitedParallelism(1)

    // エージェント
    private var agentAsr: CohereAsr? = null
    private var agentAsrId: String? = null
    private var unloadJob: Job? = null
    /** 翻訳を止めたあと、翻訳のモデルを外す仕事。 */
    private var translateUnloadJob: Job? = null
    /** 最後に止めた翻訳の仕事（モデルを外す前に、使い終わるのを待つ）。 */
    private var lastTranslateJob: Job? = null
    private var agentJob: Job? = null
    private val modelLock = Mutex()
    /** 端末の翻訳（書き起こしと翻訳のモデルを使う）が動いているあいだ true。オンライン翻訳のあいだは false。 */
    @Volatile private var deviceTranslating = false
    /** 動いている（止められて後片付け中のものも含む）エージェントの仕事の数。書き起こしのモデルを使い回すことがある。 */
    private val agentActive = java.util.concurrent.atomic.AtomicInteger(0)

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        models = ModelManager(this)
        speaker = Speaker(this) { Loudness.speechDb(settings) }
        dispatcher = AgentDispatcher(this, settings)
        headset = HeadsetLink(this)
        router.defaultTarget = settings.defaultTarget
        router.extraNames = settings.extraNamesMap()
        setupMediaSession()
        getSharedPreferences(Settings.PREFS_NAME, MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsListener)
        running = this
        // 通知の文言は、いまの状態（翻訳中・待機中など）にいつも合わせる。
        // 通知を出し直すのは起動の命令を受けたときだけだったので、翻訳を止めても「翻訳中」が残っていた
        scope.launch {
            combine(AppState.status, AppState.mode) { s, m -> s to m }
                .distinctUntilChanged()
                .collect { updateNotification() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // 終了の途中に届いた命令は受けない（古い仕事の後片付けと新しい仕事が重ならないように）
        if (tearingDown) return START_NOT_STICKY
        // 更新前の通知や、オフにする直前にキューに入った命令も無視する。
        if (!settings.agentEnabled && (intent?.action == ACTION_AGENT || intent?.action == ACTION_SEND_TEXT ||
                intent?.action == Intent.ACTION_MEDIA_BUTTON)) {
            // 再生ボタンは startForegroundService で起こされるので、前面に出さないまま止めると Android がアプリを落とす。
            // まだ前面に出ていなければ、マイクを使わない種類でいったん出してから止める
            if (!foregroundStarted) {
                runCatching {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                }
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        try {
            goForeground()
        } catch (e: RuntimeException) {
            AppState.add("起動失敗", e.message ?: "マイクの権限を確認してください")
            tearingDown = true
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_TRANSLATE_START -> startTranslation()
            ACTION_TRANSLATE_STOP -> stopTranslation()
            ACTION_TRANSLATE_TOGGLE -> if (translationRequested) stopTranslation() else startTranslation()
            ACTION_AGENT -> startAgent(fromHeadset = intent.getBooleanExtra(EXTRA_FROM_HEADSET, false))
            ACTION_SEND_TEXT -> {
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
                if (text.isNotBlank()) startAgent(text = text)
            }
            ACTION_QUIT -> { tearingDown = true; stopEverything(); stopSelf() }
            else -> {}
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // 終わり始めたら通知は出し直さない。サービスが止まったあとに出すと、消せない「翻訳中」だけが残る
        tearingDown = true
        getSharedPreferences(Settings.PREFS_NAME, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
        restartJob?.cancel()
        stopEverything()
        scope.cancel()
        // 状態の見張りは別のスレッドで動くので、出している途中の通知があれば、それが終わってから消す
        synchronized(notificationLock) {
            runCatching { getSystemService(android.app.NotificationManager::class.java).cancel(NOTIFICATION_ID) }
        }
        session?.release()
        // cancel() は JNI の終了を待たない。全子ジョブの完了後にだけ解放する。
        lifetime.invokeOnCompletion {
            Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable {
                speaker.release()
                translateAsr?.release(); agentAsr?.release(); translator?.release(); voiceGender?.release()
                headset.release()
            })
        }
        running = null
        AppState.setMode(Mode.IDLE)
        super.onDestroy()
    }

    // ---------- 翻訳 ----------

    /** 切り出した話し声と、切り出し終えた時刻（話し終わりの無音を待ち終えたとき）。 */
    private class Segment(val samples: FloatArray, val endedAt: Long, val silenceSec: Float)

    private fun newSegmentChannel() =
        Channel<Segment>(capacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private fun startTranslation() {
        translationRequested = true
        updateNotification()
        // 端末の翻訳で始めるときだけ、モデルを外すのをやめる（オンラインなら外してかまわない）
        if (settings.translateEngine == TranslateEngine.DEVICE) { translateUnloadJob?.cancel(); translateUnloadJob = null }
        if (translateJob != null || agentJob != null) return
        Loudness.reset()
        AppState.setMode(Mode.TRANSLATING)
        acquireWakeLock()
        val job = scope.launch(Dispatchers.IO) {
            try {
                sessionLock.withLock {
                    currentCoroutineContext().ensureActive()
                    // 前の翻訳の流れが終わってから消す（終わりかけの前の流れが、消したあとに古い判断を書かないように）
                    voiceGuess.reset()
                    if (settings.translateEngine != TranslateEngine.DEVICE) {
                        // オンラインで翻訳する。使えなかったときだけ、設定に従って端末の翻訳に切り替える
                        if (!runOnline()) return@withLock
                        currentCoroutineContext().ensureActive()
                        if (!settings.onlineFallback) return@withLock
                        AppState.add("オンライン翻訳", "端末の翻訳に切り替えます")
                    }
                    deviceTranslating = true
                    try {
                        if (ensureTranslateModels()) recordTranslation()
                    } finally {
                        deviceTranslating = false
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppState.add("翻訳失敗", e.message ?: "翻訳を開始できませんでした")
            }
        }
        translateJob = job
        job.invokeOnCompletion {
            scope.launch(Dispatchers.Main.immediate) {
                if (translateJob === job) stopTranslation()
                // 止めたあとに、止められた仕事が状態の文字を上書きしていたら戻す
                else if (translateJob == null && agentJob == null && !translationRequested) AppState.setStatus("待機中")
            }
        }
    }

    private suspend fun recordTranslation() = coroutineScope {
        ensureActive()
        val segments = newSegmentChannel()
        val vadPath = models.file(ModelCatalog.VAD, "silero_vad.onnx").absolutePath
        val cap = AudioCapture(this@CompanionService, headset)
        micLock.withLock {
            ensureActive()
            val silenceSec = settings.segmentSilenceMs / 1000f
            val segmenter = SpeechSegmenter(vadPath, minSilenceSec = silenceSec, maxSpeechSec = CohereAsr.MAX_SECONDS)
            try {
                if (!openTranslateMic(cap)) return@coroutineScope
                ensureActive()
                AppState.setStatus("翻訳中: ${Languages.byPlamo(settings.sourceLang).label} → ${Languages.byPlamo(settings.targetLang).label}")
                val worker = launch(Dispatchers.Default) { translateSegments(segments) }
                var reportedLostMs = 0L
                var lastCheck = android.os.SystemClock.elapsedRealtime()
                try {
                    while (isActive) {
                        val frame = cap.read() ?: run {
                            if (isActive) AppState.add("マイク", "マイクの音が途切れたので、翻訳を止めました")
                            null
                        } ?: break
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastCheck >= 10_000) {
                            lastCheck = now
                            val lost = cap.lostMs
                            // 0.3秒以上増えたときだけ書く（記録を埋めないように）
                            if (lost - reportedLostMs >= 300) {
                                AppState.add("録音", "音が合わせて約${"%.1f".format(lost / 1000f)}秒欠けました（端末が混んでいる可能性）")
                                reportedLostMs = lost
                            }
                        }
                        // 話し声と自分の読み上げを除いた音で、周りの騒音を測る（読み上げの自動音量に使う）
                        Loudness.hear(frame, ignore = segmenter.inSpeech || speaker.speaking)
                        for (seg in segmenter.accept(frame)) {
                            segments.trySend(Segment(seg, android.os.SystemClock.elapsedRealtime(), silenceSec))
                        }
                    }
                } finally {
                    worker.cancel()
                    segments.cancel()
                }
            } finally {
                speaker.callRoute = false
                cap.stop()
                segmenter.release()
            }
        }
    }

    /**
     * 翻訳用にマイクを開く。同時通訳なので、聞き取りと読み上げを同じ通話の経路で回す（読み上げ中も相手の声を聞ける）。
     * メガネの通話経路が開けないときだけ、スマホのマイクと音楽の経路に戻る。開けなければ false。
     */
    private suspend fun openTranslateMic(cap: AudioCapture): Boolean {
        val mic = MicSource.GLASSES
        if (!cap.start(mic, settings.glassesMicMethod, settings.glassesAddress, communication = true)) {
            AppState.add("失敗", "マイクを開けませんでした")
            return false
        }
        // 通話として開けたときだけ、読み上げも同じ通話の経路に流す（エコーキャンセルが効く）
        speaker.callRoute = cap.inCommunication
        if (!cap.inCommunication) {
            AppState.add("マイク", "メガネの通話経路を開けなかったので、読み上げは音楽の経路で流します（読み上げを拾うことがあります）")
        }
        AppState.add("マイク", if (cap.usingGlassesMic) "メガネ（${cap.methodUsed}）" else "メガネのマイクを開けず、スマホのマイクで聞いています")
        AppState.add("マイク", "${cap.methodUsed}、エコーキャンセラー${if (cap.echoCancel) "あり" else "なし"}")
        return true
    }

    /** 書き起こし終えた1件（翻訳の待ち行列に入る）。 */
    private class Heard(item: Segment, val text: String, val voice: Deferred<VoiceCue>?, val t0: Long, val t1: Long) {
        // 翻訳待ちの間は計測に使う数値だけを残す。音声は声の推定が終われば解放できる。
        val endedAt = item.endedAt
        val silenceSec = item.silenceSec
        val sampleCount = item.samples.size
    }

    /** 読み上げの声を決めるもと。計算は翻訳と並べて動かし、決めるのは訳の順に行う（前の判断を引き継ぐため）。 */
    private class VoiceCue(val fixed: VoiceGender?, val match: Boolean, val prob: Float?, val hz: Float?)

    /**
     * 書き起こしと翻訳を別々の流れで動かす。前の文を訳しているあいだに次の文を書き起こせるので、
     * 続けて話されたときの待ちが短くなる（書き起こしは2スレッド、翻訳は4スレッドで CPU を分け合う）。
     */
    private suspend fun translateSegments(segments: Channel<Segment>) = coroutineScope {
        val base = "翻訳中: ${Languages.byPlamo(settings.sourceLang).label} → ${Languages.byPlamo(settings.targetLang).label}"
        val heard = Channel<Heard>(capacity = 8)
        val translating = launch { for (h in heard) translateOne(h, base) }
        try {
            for (item in segments) {
                currentCoroutineContext().ensureActive()
                val seg = item.samples
                val asr = translateAsr ?: continue
                val t0 = android.os.SystemClock.elapsedRealtime()
                val src = runCatching { asr.transcribe(seg) }.getOrDefault("")
                val t1 = android.os.SystemClock.elapsedRealtime()
                currentCoroutineContext().ensureActive()
                if (src.isBlank()) continue
                // 訳す先の言語（日本語など）で話された声は、訳さず読み上げもしない。書き起こしの文字で決める
                val own = Languages.byPlamo(settings.targetLang)
                val ownCode = own.cohere
                val heardCode = Languages.byPlamo(settings.sourceLang).cohere
                if (settings.skipOwnLanguage && ownCode != null && heardCode != null &&
                    OwnLanguage.shouldSkip(src, ownCode, heardCode)
                ) {
                    AppState.add("${own.label}（訳さない）", src)
                    continue
                }
                // 読み上げる声は、元の声の特徴と高さで決める（訳さない自分の声は数えない）。
                // 計算は翻訳と並べて動かし、訳を待つあいだに済ませる（書き起こしと翻訳のあいだで待たせない）
                val voice = if (settings.speakTranslation) async(voiceDispatcher) { voiceCue(seg) } else null
                AppState.add("原文", src)
                heard.send(Heard(item, src, voice, t0, t1))
            }
        } finally {
            heard.close()
            // 書き起こし済みの分を訳し終えてから終わる（止められたときは一緒に止まる）。
            // 止められていても、訳している最中の翻訳が戻るのを待ってから直前の訳を消す（途中の訳が残らないように）
            withContext(NonCancellable) { translating.join() }
            translator?.clearHistory()
        }
    }

    private suspend fun translateOne(h: Heard, base: String) {
        val tr = translator ?: return
        val t1b = android.os.SystemClock.elapsedRealtime()
        val out = runCatching {
            tr.translate(
                text = h.text,
                sourceLang = settings.sourceLang,
                targetLang = settings.targetLang,
                form = settings.form,
                historyTurns = settings.historyTurns,
                glossary = settings.glossaryEntries(),
                context = settings.context.ifBlank { null },
            )
        }.getOrDefault("")
        // 訳が空でも、声の判断は話された順に進めておく
        val gender = h.voice?.await()?.let { applyVoice(it) }
        currentCoroutineContext().ensureActive()
        if (out.isBlank()) return
        val t2 = android.os.SystemClock.elapsedRealtime()
        // 端末でどこに時間がかかっているかを見られるように、直近の1件の内訳を状態に出す。
        // 「話し終わりから」は、話し終わりの無音を待つ時間（設定の「話し終わりとみなす無音」）も含める
        val fromEnd = (t2 - h.endedAt) / 1000f + h.silenceSec
        val wait = (h.t0 - h.endedAt) + (t1b - h.t1)
        AppState.setStatus(
            "$base（直近: 話し終わりから約${"%.1f".format(fromEnd)}秒。" +
                "書き起こし${"%.1f".format((h.t1 - h.t0) / 1000f)}秒・翻訳${"%.1f".format((t2 - t1b) / 1000f)}秒・" +
                "待ち${"%.1f".format(wait / 1000f)}秒、声${"%.1f".format(h.sampleCount / 16000f)}秒分）",
        )
        AppState.add("訳", out)
        if (settings.speakTranslation && AppState.mode.value == Mode.TRANSLATING) {
            speaker.speak(
                out, settings.targetLang, gender = gender,
                rate = settings.speechRate / 100f, maxRate = settings.catchUpRate / 100f,
            )
        }
    }

    // ---------- オンライン翻訳 ----------

    /**
     * オンラインで翻訳する。止められたときは false、使えなかった（キーがない・鍵が違う・上限・繋がらない）ときは true を返す。
     * 端末のモデル（書き起こしと翻訳、合わせて約1.5GB）は読み込まない。話し声の検出（VAD）だけ端末で動かす。
     */
    private suspend fun runOnline(): Boolean {
        val plan = OnlinePlan.from(settings).getOrElse {
            AppState.add("オンライン翻訳", it.message ?: "使えません")
            return true
        }
        val vad = ModelCatalog.VAD
        if (models.statuses(listOf(vad))[vad.id] !is ModelStatus.Ready) {
            AppState.add("失敗", "${vad.label} は${statusText(models.statuses(listOf(vad))[vad.id])}。話し声の検出に使うので、モデル欄から取得してください")
            return false
        }
        return recordOnline(plan)
    }

    private suspend fun recordOnline(plan: OnlinePlan): Boolean = coroutineScope {
        val vadPath = models.file(ModelCatalog.VAD, "silero_vad.onnx").absolutePath
        val cap = AudioCapture(this@CompanionService, headset)
        val failed = java.util.concurrent.atomic.AtomicReference<LiveEvent.Failed?>(null)
        var ownReason: String? = null
        micLock.withLock {
            ensureActive()
            val segmenter = SpeechSegmenter(vadPath, minSilenceSec = 0.5f, maxSpeechSec = CohereAsr.MAX_SECONDS)
            var player: OnlinePlayer? = null
            val src = TranscriptJoiner()
            val out = TranscriptJoiner()
            val lastText = java.util.concurrent.atomic.AtomicLong(0L)
            val greeted = java.util.concurrent.atomic.AtomicBoolean(false)
            // 止めたあとに届いた訳（OpenAI は閉じ終わるまで最長15秒届く）は記録にも声にも出さない
            val ended = java.util.concurrent.atomic.AtomicBoolean(false)
            try {
                if (!openTranslateMic(cap)) return@withLock
                ensureActive()
                val p = runCatching {
                    OnlinePlayer(cap.inCommunication, speed = settings.speechRate / 100f, maxSpeed = settings.catchUpRate / 100f, levelDb = { Loudness.speechDb(settings) })
                }.getOrElse {
                    ownReason = "訳の声を流す準備ができませんでした（${it.javaClass.simpleName}）"
                    failed.set(LiveEvent.Failed(FailKind.PROTOCOL, ownReason!!))
                    return@withLock
                }
                player = p
                val target = Languages.byPlamo(settings.targetLang).label
                val base = "オンライン翻訳中（${plan.label}）: 相手の言葉は自動で判別 → $target"
                AppState.setStatus(base)
                AppState.add("オンライン翻訳", "${plan.label}で訳します。話し声があるあいだだけ音を送ります")
                fun addLines(kind: String, lines: List<String>) {
                    lines.forEach { AppState.add(kind, it) }
                }
                val t = OnlineTranslator(
                    plan.protocol,
                    WebSocketLink.connector(plan.protocol, plan.cfg),
                    listener@{ e ->
                        if (ended.get() && e !is LiveEvent.Failed) return@listener
                        when (e) {
                            LiveEvent.Ready -> if (greeted.compareAndSet(false, true)) {
                                AppState.add("オンライン翻訳", "繋がりました")
                            }
                            is LiveEvent.SourceText -> {
                                lastText.set(android.os.SystemClock.elapsedRealtime())
                                addLines("原文", synchronized(src) { src.add(e.text) })
                            }
                            is LiveEvent.TranslatedText -> {
                                lastText.set(android.os.SystemClock.elapsedRealtime())
                                addLines("訳", synchronized(out) { out.add(e.text) })
                            }
                            LiveEvent.TurnComplete -> {
                                synchronized(src) { src.flush() }?.let { AppState.add("原文", it) }
                                synchronized(out) { out.flush() }?.let { AppState.add("訳", it) }
                            }
                            is LiveEvent.Audio -> if (settings.speakTranslation && AppState.mode.value == Mode.TRANSLATING) p.write(e.pcm)
                            is LiveEvent.Notice -> AppState.add("オンライン翻訳", e.message)
                            is LiveEvent.Failed -> failed.set(e)
                            else -> {}
                        }
                        Unit
                    },
                    plan.params,
                    OnlineUsage(),
                )
                // 最初の一言で繋ぐのを待たないよう、先に繋いでおく（音は話し始めるまで送らない）。
                // OpenAI は音のない接続の料金や扱いを確かめていないので、話し始めてから繋ぐ
                if (plan.provider == OnlineProvider.GEMINI) t.warmUp()
                var lastSaved = 0.0 to 0.0
                var lastCheck = android.os.SystemClock.elapsedRealtime()
                fun saveUsage() {
                    val now = t.usage.totals()
                    val dIn = now.first - lastSaved.first
                    val dOut = now.second - lastSaved.second
                    lastSaved = now
                    val cost = if (plan.tier == OnlineTier.PAID) OnlineUsage.costUsd(plan.provider, dIn, dOut, plan.cfg.sourceTranscript) else 0.0
                    settings.addOnlineUsage(dIn, dOut, cost)
                }
                try {
                    while (isActive && failed.get() == null) {
                        val frame = cap.read() ?: run {
                            if (isActive) AppState.add("マイク", "マイクの音が途切れたので、翻訳を止めました")
                            null
                        } ?: break
                        val speech = run {
                            segmenter.accept(frame)
                            segmenter.inSpeech
                        }
                        Loudness.hear(frame, ignore = speech || p.speaking)
                        t.feed(frame, speech)
                        val now = android.os.SystemClock.elapsedRealtime()
                        // 文の終わりの記号が来ないまま止まった文字も、少し待って出す
                        val lt = lastText.get()
                        if (lt != 0L && now - lt > 1500 && lastText.compareAndSet(lt, 0L)) {
                            synchronized(src) { src.flush() }?.let { AppState.add("原文", it) }
                            synchronized(out) { out.flush() }?.let { AppState.add("訳", it) }
                        }
                        if (now - lastCheck >= 10_000) {
                            lastCheck = now
                            saveUsage()
                            val d = settings.onlineToday()
                            val cost = if (plan.tier == OnlineTier.PAID) "・推定 $${"%.2f".format(d.costUsd)}" else ""
                            AppState.setStatus("$base（今日 送った音${"%.0f".format(d.inputSec / 60)}分$cost${if (t.connected) "" else "・待機中"}）")
                        }
                    }
                } finally {
                    ended.set(true)
                    t.stop()
                    saveUsage()
                    // 文の終わりの記号が来ないまま残った文字も記録に出す
                    synchronized(src) { src.flush() }?.let { AppState.add("原文", it) }
                    synchronized(out) { out.flush() }?.let { AppState.add("訳", it) }
                }
            } finally {
                player?.release()
                speaker.callRoute = false
                cap.stop()
                segmenter.release()
            }
        }
        val f = failed.get() ?: return@coroutineScope false
        AppState.add(
            "オンライン翻訳",
            ownReason ?: when (f.kind) {
                FailKind.AUTH -> "APIキーが受け付けられませんでした。キーを確かめてください（${f.message}）"
                FailKind.QUOTA -> if (plan.tier == OnlineTier.FREE) "無料枠の上限に達しました（${f.message}）" else "上限か残高の不足で止まりました（${f.message}）"
                FailKind.PROTOCOL -> "設定が受け付けられませんでした（${f.message}）"
                FailKind.NETWORK, FailKind.SERVER -> "繋がりませんでした（${f.message}）"
            },
        )
        true
    }

    private fun pauseTranslation() {
        val job = translateJob
        translateJob = null
        if (job != null) lastTranslateJob = job
        job?.cancel()
        translator?.cancel()
    }

    /**
     * 翻訳の最中に、始めたときにしか読まない設定（言語・翻訳の方式・モデル）が変わったら、翻訳を始め直す。
     * 書き起こしの言語やオンラインの接続は始めるときに決まるので、そのままだと訳す向きだけが変わって訳がおかしくなる。
     * 入れ替えボタンは2つの設定を続けて書くので、少し待ってまとめて1回だけ始め直す。
     */
    private val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in RESTART_KEYS) scheduleTranslationRestart()
    }
    private var restartJob: Job? = null

    private fun scheduleTranslationRestart() {
        if (tearingDown || !translationRequested) return
        restartJob?.cancel()
        restartJob = scope.launch(Dispatchers.Main.immediate) {
            delay(400)
            if (tearingDown || !translationRequested || agentJob != null || translateJob == null) return@launch
            AppState.add("翻訳", "言語か翻訳の方式が変わったので、翻訳を始め直します")
            pauseTranslation()
            speaker.stop()
            startTranslation()
        }
    }

    private fun stopTranslation() {
        translationRequested = false
        updateNotification()
        pauseTranslation()
        if (agentJob == null) {
            speaker.stop()
            AppState.setMode(Mode.IDLE)
            AppState.setStatus("待機中")
            releaseWakeLock()
            scheduleTranslateUnload()
        }
    }

    /**
     * 翻訳を止めたら、翻訳の書き起こしと翻訳モデルをメモリから外す（設定で切れる）。
     * 使い終わるのを待ってから外し、外す前にもう一度、翻訳もエージェントも動いていないことを確かめる。
     * そのあとで始まった翻訳やエージェントは、モデルの鍵を待ってから読み込み直すので、外したモデルを使うことはない。
     */
    private fun scheduleTranslateUnload() {
        if (!settings.releaseTranslateModelsOnStop) return
        translateUnloadJob?.cancel()
        val last = lastTranslateJob
        translateUnloadJob = scope.launch {
            last?.join()
            // 翻訳の仕事の鍵（sessionLock）は取らない。オンライン翻訳はその鍵を持ったまま動くが、端末のモデルは使わないので外してよい。
            // 端末の翻訳やエージェント（止められて後片付け中のものも含む）がモデルを使っているあいだは、終わるまで待つ（最長1分）。
            // そのあとで始まる端末の翻訳やエージェントは、モデルの鍵（modelLock）を待ってから読み込み直す。
            // 終了するときは onDestroy でまとめて解放するので、ここでは外さない
            var waited = 0
            while ((deviceTranslating || agentActive.get() > 0) && waited < 120) { delay(500); waited++ }
            modelLock.withLock {
                val idle = withContext(Dispatchers.Main) {
                    !tearingDown && !deviceTranslating && agentActive.get() == 0 && agentJob == null
                }
                if (!idle) return@withLock
                val had = translateAsr != null || translator != null
                translateAsr?.release(); translateAsr = null; translateAsrId = null
                translator?.release(); translator = null; translatorId = null
                voiceGender?.release(); voiceGender = null
                if (had) AppState.add("省電力", "翻訳のモデルをメモリから外しました（次に始めるときに読み込み直します）")
            }
        }
    }

    private fun voiceCue(seg: FloatArray): VoiceCue = runCatching {
        when (settings.voiceMode) {
            // 声の特徴のモデルがあればそれで見分け、ないか計算に失敗したら声の高さだけで決める
            VoiceMode.MATCH_SPEAKER -> {
                val p = voiceGender?.let { g -> runCatching { g.femaleProbability(seg) }.getOrNull() }
                VoiceCue(null, true, p, if (p == null) VoicePitch.medianHz(seg) else null)
            }
            VoiceMode.FEMALE -> VoiceCue(VoiceGender.FEMALE, false, null, null)
            VoiceMode.MALE -> VoiceCue(VoiceGender.MALE, false, null, null)
            VoiceMode.ENGINE_DEFAULT -> VoiceCue(null, false, null, null)
        }
    }.getOrElse { VoiceCue(null, true, null, null) }

    private fun applyVoice(c: VoiceCue): VoiceGender? = when {
        !c.match -> c.fixed
        c.prob != null -> voiceGuess.updateProbability(c.prob)
        else -> voiceGuess.update(c.hz)
    }

    private fun statusText(st: ModelStatus?): String = when (st) {
        is ModelStatus.Downloading -> "取得中（${(st.fraction * 100).toInt()}%${st.note?.let { "、$it" } ?: ""}）"
        is ModelStatus.Failed -> "取得に失敗したまま（${st.reason}）"
        else -> "まだ端末にありません"
    }

    /**
     * 選んだモデルが使えなければ、同じ種類で保存済みのものに切り替える（ほかのモデルの取得中でも翻訳を始められるように）。
     * どれもなければ null。
     */
    private fun pickReady(kind: String, wanted: ModelSpec, all: List<ModelSpec>, st: Map<String, ModelStatus>): ModelSpec? {
        val chosen = ModelChoice.pick(wanted, all) { st[it.id] is ModelStatus.Ready }
        if (chosen == wanted) return wanted
        val other = chosen
        if (other != null) {
            AppState.add("モデル", "${kind}に選んだ ${wanted.label} は${statusText(st[wanted.id])}ので、保存済みの ${other.label} を使います")
            return other
        }
        AppState.add("失敗", "${wanted.label} は${statusText(st[wanted.id])}。モデル欄から取得してください")
        return null
    }

    private suspend fun ensureTranslateModels(): Boolean = modelLock.withLock {
        val vad = ModelCatalog.VAD
        val st = models.statuses(listOf(vad) + ModelCatalog.ASR + ModelCatalog.TRANSLATORS)
        if (st[vad.id] !is ModelStatus.Ready) {
            AppState.add("失敗", "${vad.label} は${statusText(st[vad.id])}。モデル欄から取得してください")
            return false
        }
        val asrSpec = pickReady(
            "翻訳の書き起こし", ModelCatalog.byId(settings.translateAsrModel) ?: ModelCatalog.COHERE_NANO, ModelCatalog.ASR, st,
        ) ?: return false
        val trSpec = pickReady(
            "翻訳モデル", ModelCatalog.byId(settings.translatorModel) ?: ModelCatalog.PLAMO_08B, ModelCatalog.TRANSLATORS, st,
        ) ?: return false
        val lang = Languages.byPlamo(settings.sourceLang).cohere ?: "en"
        val loadStart = android.os.SystemClock.elapsedRealtime()
        var loaded = false
        if (translateAsr == null || translateAsr?.lang != lang || translateAsrId != asrSpec.id) {
            loaded = true
            currentCoroutineContext().ensureActive()
            AppState.setStatus("書き起こしモデルを読み込み中")
            translateAsr?.release(); translateAsr = null
            translateAsr = CohereAsr(models.dir(asrSpec), lang, settings.asrThreads)
            translateAsrId = asrSpec.id
        }
        val asrDone = android.os.SystemClock.elapsedRealtime()
        if (translator == null || translatorId != trSpec.id) {
            loaded = true
            currentCoroutineContext().ensureActive()
            AppState.setStatus("翻訳モデルを読み込み中")
            translator?.release(); translator = null
            val gguf = File(models.dir(trSpec), trSpec.files.first().name)
            translator = PlamoTranslator(gguf, settings.llmThreads)
            translatorId = trSpec.id
        }
        // 読み上げの声を話している人に合わせるときだけ、男女を見分けるモデルも読み込む（なければ声の高さで決める）
        val wantsVoiceModel = settings.voiceMode == VoiceMode.MATCH_SPEAKER && settings.speakTranslation
        if (!wantsVoiceModel) {
            // 使わない設定に変えたなら外す（ここは翻訳の流れが始まる前なので、使っている途中ではない）
            voiceGender?.release(); voiceGender = null
        } else if (voiceGender == null) {
            if (models.isReady(ModelCatalog.SPEAKER_VOICE)) {
                val f = File(models.dir(ModelCatalog.SPEAKER_VOICE), ModelCatalog.SPEAKER_VOICE.files.first().name)
                voiceGender = runCatching { VoiceGenderEstimator(f.absolutePath) }
                    .onFailure { AppState.add("読み上げ", "声の男女を見分けるモデルを読み込めなかったので、声の高さで決めます") }
                    .getOrNull()
            } else if (!voiceModelNoticeShown) {
                voiceModelNoticeShown = true
                AppState.add("読み上げ", "声の男女を見分けるモデルがないので、声の高さで決めます（「モデル」の欄から取得できます）")
            }
        }
        if (loaded) {
            val end = android.os.SystemClock.elapsedRealtime()
            AppState.add(
                "モデル",
                "読み込みに${"%.1f".format((end - loadStart) / 1000f)}秒（書き起こし${"%.1f".format((asrDone - loadStart) / 1000f)}秒・" +
                    "翻訳${"%.1f".format((end - asrDone) / 1000f)}秒）",
            )
        }
        true
    }

    // ---------- エージェント ----------

    private fun startAgent(fromHeadset: Boolean = false, text: String? = null) {
        if (!settings.agentEnabled) return
        if (agentJob != null) {
            if (text != null) {
                AppState.add("未送信", "前の依頼を処理中です: $text")
                return
            }
            agentJob?.cancel()
            speaker.beepDone()
            return
        }
        if (text == null && !settings.showWhenLocked &&
            getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) {
            AppState.add("エージェント", "ロック解除後に呼び出してください")
            return
        }
        pauseTranslation()
        acquireWakeLock()
        speaker.stop()
        AppState.setMode(if (text == null) Mode.AGENT_LISTENING else Mode.AGENT_WAITING)
        val job = scope.launch(Dispatchers.IO) {
            agentActive.incrementAndGet()
            try {
                if (text == null) listenAndDispatch(fromHeadset) else sessionLock.withLock {
                    currentCoroutineContext().ensureActive()
                    router.defaultTarget = settings.defaultTarget
                    router.extraNames = settings.extraNamesMap()
                    AppState.add("指示", text)
                    dispatch(router.route(text))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppState.add("エージェント失敗", e.message ?: "依頼を処理できませんでした")
            } finally {
                agentActive.decrementAndGet()
            }
        }
        agentJob = job
        job.invokeOnCompletion {
            scope.launch(Dispatchers.Main.immediate) {
                if (agentJob !== job) return@launch
                agentJob = null
                if (text == null || !settings.agentEnabled) scheduleAgentAsrUnload()
                if (translationRequested) startTranslation() else restoreAfterAgent()
            }
        }
    }

    /**
     * 声での依頼。メガネからの呼び出しには5秒以内に応える必要があるので、
     * 翻訳の書き起こしやモデルの読み込みを待たずに、マイクだけ先に開く（sessionLock は書き起こしの直前まで取らない）。
     */
    private suspend fun listenAndDispatch(fromHeadset: Boolean) {
        val (asr, samples) = micLock.withLock {
            currentCoroutineContext().ensureActive()
            val cap = openAgentMic(settings.agentMic, fromHeadset) ?: return
            try {
                val loaded = ensureAgentAsr() ?: return
                currentCoroutineContext().ensureActive()
                // 読み込みを待つあいだに溜まった音は捨て、合図のあとから聞く
                cap.discardBuffered()
                speaker.beep()
                AppState.setStatus("聞いています")
                loaded to listenOnce(cap)
            } finally {
                cap.stop()
            }
        }
        currentCoroutineContext().ensureActive()
        speaker.beepDone()
        if (samples.isEmpty()) { AppState.add("エージェント", "声が聞こえませんでした"); return }

        sessionLock.withLock {
            currentCoroutineContext().ensureActive()
            router.defaultTarget = settings.defaultTarget
            router.extraNames = settings.extraNamesMap()
            AppState.setStatus("書き起こし中")
            val text = samples.joinToString(" ") { asr.transcribe(it) }.trim()
            currentCoroutineContext().ensureActive()
            if (text.isBlank()) { speaker.speak("聞き取れませんでした", "ja"); return }
            AppState.add("指示", text)
            dispatch(router.route(text))
        }
    }

    private suspend fun dispatch(cmd: RoutedCommand) {
        currentCoroutineContext().ensureActive()
        AppState.setMode(Mode.AGENT_WAITING)
        val outcome = dispatcher.send(cmd)
        currentCoroutineContext().ensureActive()
        val spoken = outcome.spoken ?: return
        if (settings.speakAgentReply) speaker.speak(SpeechText.forSpeech(spoken), "ja", flush = true)
    }

    private fun restoreAfterAgent() {
        if (translateJob == null) {
            AppState.setMode(Mode.IDLE)
            AppState.setStatus("待機中")
            releaseWakeLock()
            // エージェントの途中で翻訳を止めたときも、翻訳のモデルを外す
            scheduleTranslateUnload()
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
                currentCoroutineContext().ensureActive()
                val f = cap.read() ?: break
                elapsed += frameMs
                out += seg.accept(f)
                silentMs = if (seg.inSpeech) 0 else silentMs + frameMs
                if (out.isEmpty() && !seg.inSpeech && elapsed > 8000) break
                if (out.isNotEmpty() && !seg.inSpeech && silentMs > 1200) break
                if (elapsed > 120_000) break
            }
        } finally {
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
        if (spec.id == translateAsrId && t != null && t.lang == "ja") return t
        if (agentAsr == null || agentAsrId != spec.id) {
            currentCoroutineContext().ensureActive()
            AppState.setStatus("書き起こしモデルを読み込み中")
            agentAsr?.release(); agentAsr = null
            agentAsr = CohereAsr(models.dir(spec), "ja", settings.asrThreads)
            agentAsrId = spec.id
        }
        agentAsr
    }

    private fun scheduleAgentAsrUnload() {
        val min = if (settings.agentEnabled) settings.unloadAgentAsrAfterMin else 0
        unloadJob?.cancel()
        if (min <= 0 && settings.agentEnabled) return
        unloadJob = scope.launch {
            delay(min * 60_000L)
            val had = modelLock.withLock {
                val loaded = agentAsr != null
                agentAsr?.release(); agentAsr = null; agentAsrId = null
                loaded
            }
            // 読み込んでいなかったときは書かない（エージェントをオフにするたび、設定を読み込むたびに記録が増えないように）
            if (had) AppState.add("省電力", "エージェント用の書き起こしモデルを外しました")
        }
    }

    // ---------- 共通 ----------

    private fun stopEverything() {
        val agent = agentJob
        agentJob = null
        agent?.cancel()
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
                if (!settings.agentEnabled || !settings.mediaButtonForAgent) return false
                if (ev.action != KeyEvent.ACTION_DOWN || ev.repeatCount > 0) return true
                when (ev.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK,
                    KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> { startAgent(); return true }
                    KeyEvent.KEYCODE_MEDIA_NEXT -> {
                        if (translationRequested) stopTranslation() else startTranslation(); return true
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
        s.isActive = settings.agentEnabled && settings.mediaButtonForAgent
        session = s
        // 診断画面の入力テスト中だけ、メディアボタンを受け取れるようにする
        scope.launch {
            AppState.inputTest.collect { withContext(Dispatchers.Main) { refreshMediaSession() } }
        }
    }

    fun refreshMediaSession() {
        session?.isActive = (settings.agentEnabled && settings.mediaButtonForAgent) || AppState.inputTest.value
    }

    private fun goForeground() {
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        foregroundStarted = true
    }

    /** マイクの種類で前面に出たか。エージェントがオフで届いた命令だけで起きたときは false のまま止める */
    private var foregroundStarted = false

    /** 終了の途中か。立っている間は通知を出し直さない。 */
    @Volatile private var tearingDown = false

    /** 通知を出すのと消すのが、別々のスレッドで入れ違わないようにする。 */
    private val notificationLock = Any()

    /** 前景サービスの通知を、いまの状態で出し直す（同じ番号なので置き換わる）。 */
    private fun updateNotification() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val n = buildNotification()
        // 終了の印を確かめてから出すまでを、消す側と同じ鍵でひとまとめにする（確かめた直後に消されて、消したあとに出るのを防ぐ）
        synchronized(notificationLock) {
            if (tearingDown) return
            runCatching { getSystemService(android.app.NotificationManager::class.java).notify(NOTIFICATION_ID, n) }
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        fun action(a: String, req: Int) = PendingIntent.getService(
            this, req, Intent(this, CompanionService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, EyewearApp.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Eyewear Companion")
            .setContentText(AppState.status.value.ifBlank { "待機中" })
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, if (translationRequested) "翻訳を止める" else "翻訳を始める", action(ACTION_TRANSLATE_TOGGLE, 1))
            .apply {
                if (settings.agentEnabled) addAction(0, "エージェント", action(ACTION_AGENT, 2))
            }
            .addAction(0, "終了", action(ACTION_QUIT, 3))
            .build()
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

        /** 翻訳を始めるときにだけ読む設定。翻訳中に変わったら始め直す */
        private val RESTART_KEYS = setOf("sourceLang", "targetLang", "translateEngine", "translateAsrModel", "translatorModel")

        // 設定画面とバックアップ復元で共用。翻訳用の録音・モデルは止めない。
        fun applyAgentPreference(context: Context) {
            val enabled = Settings(context).agentEnabled
            if (!enabled) AppHandoff.clearNotifications(context)
            val service = running ?: return
            if (!enabled) {
                val job = service.agentJob
                if (job != null) {
                    job.cancel()
                    service.speaker.stop()
                } else {
                    service.scheduleAgentAsrUnload()
                }
            }
            service.refreshMediaSession()
            service.updateNotification()
        }

        fun send(context: Context, action: String, text: String? = null, fromHeadset: Boolean = false) {
            if ((action == ACTION_AGENT || action == ACTION_SEND_TEXT) && !Settings(context).agentEnabled) return
            val i = Intent(context, CompanionService::class.java).setAction(action)
            if (text != null) i.putExtra(EXTRA_TEXT, text)
            if (fromHeadset) i.putExtra(EXTRA_FROM_HEADSET, true)
            if (action == ACTION_QUIT && running == null) return
            try {
                context.startForegroundService(i)
            } catch (e: RuntimeException) {
                AppState.add("起動失敗", e.message ?: "サービスを開始できませんでした")
            }
        }
    }
}
