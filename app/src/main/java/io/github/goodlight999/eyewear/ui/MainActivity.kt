package io.github.goodlight999.eyewear.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.IconButton
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.goodlight999.eyewear.AgentRoute
import io.github.goodlight999.eyewear.AppState
import io.github.goodlight999.eyewear.MicSource
import io.github.goodlight999.eyewear.Mode
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.TranslateEngine
import io.github.goodlight999.eyewear.agent.AppAutomationService
import io.github.goodlight999.eyewear.agent.TermuxBridge
import io.github.goodlight999.eyewear.core.AgentTarget
import io.github.goodlight999.eyewear.core.Languages
import io.github.goodlight999.eyewear.core.PlamoPrompt
import io.github.goodlight999.eyewear.model.ModelCatalog
import io.github.goodlight999.eyewear.model.ModelJobs
import io.github.goodlight999.eyewear.model.ModelSpec
import io.github.goodlight999.eyewear.VoiceMode
import io.github.goodlight999.eyewear.core.ModelStatus
import io.github.goodlight999.eyewear.core.VoiceGender
import io.github.goodlight999.eyewear.util.Loudness
import io.github.goodlight999.eyewear.util.Speaker
import kotlin.math.roundToInt
import io.github.goodlight999.eyewear.service.CompanionService
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // Termux が入っていないと Termux の権限は必ず「なし」で返るので、知らせの対象から外す
        val denied = result.filterValues { !it }.keys - TermuxBridge.PERMISSION
        if (denied.isEmpty()) return@registerForActivityResult
        // 2回断ると Android はもう尋ねてくれないので、アプリの設定画面から許可してもらう
        val blocked = denied.filter { !shouldShowRequestPermissionRationale(it) }
        AppState.add(
            "権限",
            if (blocked.isNotEmpty()) "許可されていない権限があります。「アプリの設定を開く」から許可してください"
            else "許可されていない権限があります",
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // この画面で音量ボタンを押したら、読み上げと同じメディア音量が変わるように
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        val settings = Settings(this)
        setContent {
            EyewearTheme {
                MainScreen(
                    settings = settings,
                    askPermissions = {
                        permissions.launch(
                            buildList {
                                add(Manifest.permission.RECORD_AUDIO)
                                if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                                add(Manifest.permission.BLUETOOTH_CONNECT)
                                if (settings.agentEnabled) add(TermuxBridge.PERMISSION)
                            }.toTypedArray()
                        )
                    },
                )
            }
        }
    }
}

private fun automationEnabled(context: Context): Boolean {
    val enabled = AndroidSettings.Secure.getString(
        context.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ) ?: return false
    val me = ComponentName(context, AppAutomationService::class.java).flattenToString()
    return enabled.split(':').any { it.equals(me, ignoreCase = true) }
}

private fun granted(context: Context, permission: String) =
    context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MainScreen(settings: Settings, askPermissions: () -> Unit) {
    val context = LocalContext.current
    var agentEnabled by remember(settings) { mutableStateOf(settings.agentEnabled) }
    var engine by remember(settings) { mutableStateOf(settings.translateEngine) }
    val mode by AppState.mode.collectAsState()
    val status by AppState.status.collectAsState()
    val log by AppState.log.collectAsState()
    // スクロールで先頭行が画面外に出ても、ダウンロードの監視を続ける。
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                ModelJobs.refresh(context)
                delay(1000)
            }
        }
    }
    val active = when (mode) {
        Mode.IDLE -> null
        Mode.TRANSLATING -> "翻訳中"
        Mode.AGENT_LISTENING -> "聞いています"
        Mode.AGENT_WAITING -> "返事を待っています"
    }
    fun translate() = CompanionService.send(context, if (mode == Mode.TRANSLATING)
        CompanionService.ACTION_TRANSLATE_STOP else CompanionService.ACTION_TRANSLATE_START)
    fun agent() = CompanionService.send(context, CompanionService.ACTION_AGENT)

    CompanionLayout(active?.let { if (status.isBlank()) it else "$it　$status" }, stop = {
        if (mode == Mode.TRANSLATING) translate() else if (mode != Mode.IDLE) agent()
    }) { page, go ->
        when (page) {
            Page.HOME -> {
                item {
                    Section("リアルタイム翻訳")
                    TextButton(onClick = { go(Page.ENGINE) }) {
                        Text(engine.label)
                        Symbol("M10 7 L15 12 L10 17")
                    }
                    LanguagePair(settings)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { translate() }, shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                        Text(if (mode == Mode.TRANSLATING) "翻訳を止める" else "翻訳を始める")
                    }
                }
                if (agentEnabled) {
                    item {
                        HorizontalDivider(Modifier.padding(top = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        Section("AI に依頼")
                        Choice("通常の宛先", AgentTarget.entries.map { it.label to it }, settings.defaultTarget) {
                            settings.defaultTarget = it
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(onClick = { agent() }, shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                            Text(if (mode == Mode.AGENT_LISTENING || mode == Mode.AGENT_WAITING)
                                "依頼の処理を止める" else "エージェントに話す")
                        }
                    }
                    item(key = "typed-command") { TypedCommand(context, mode) }
                }
                item {
                    if (!granted(context, Manifest.permission.RECORD_AUDIO) ||
                        !granted(context, Manifest.permission.BLUETOOTH_CONNECT)) {
                        Destination(Page.SETUP, "マイクとBluetoothの許可を確認", go)
                    }
                    log.lastOrNull()?.let { line ->
                        Section("最新の記録")
                        Text(line.text, maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
            }
            Page.DEVICE -> item { GlassesPanel(settings) }
            Page.SETTINGS -> {
                item { Section("音声と翻訳") }
                item { Destination(Page.ENGINE, engine.label, go) }
                item { Destination(Page.TRANSLATION, "文体・発話の区切り・用語集", go) }
                item { Destination(Page.VOICE, "${settings.voiceMode.label}　${settings.speechRate}%", go) }
                item(key = "agent-enabled") {
                    Section("AI に依頼")
                    Toggle("AIエージェントを使う", agentEnabled) {
                        settings.agentEnabled = it
                        agentEnabled = it
                        CompanionService.applyAgentPreference(context)
                    }
                }
                if (agentEnabled) {
                    item { Destination(Page.AGENT, settings.agentMic.label, go) }
                    item { Destination(Page.ROUTES, "通常の宛先　${settings.defaultTarget.label}", go) }
                }
                item { Section("オフライン") }
                item { Destination(Page.MODELS, "選択・ダウンロード・削除", go) }
                item { Destination(Page.PERFORMANCE, "スレッド数・モデルの解放", go) }
                item { Section("アプリ") }
                item { Destination(Page.SETUP, if (agentEnabled) "マイク・Bluetooth・自動操作" else "マイク・Bluetooth", go) }
                item { Destination(Page.BACKUP, "書き出し・読み込み", go) }
                item { SetupRow("診断", "開く") {
                    context.startActivity(Intent(context, DiagnosticsActivity::class.java))
                } }
            }
            Page.ENGINE -> {
                item {
                    Choice("翻訳のしかた", TranslateEngine.entries.map { it.label to it }, engine) {
                        settings.translateEngine = it
                        engine = it
                    }
                }
                if (engine == TranslateEngine.DEVICE) {
                    item {
                        Text("音声は端末内で処理します。初回は Wi-Fi でモデルをダウンロードしてください。",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    modelItems(settings, context, translationOnly = true)
                } else {
                    item { OnlineTranslateSettings(settings, engine) }
                }
            }
            Page.TRANSLATION -> item { TranslationSettings(settings) }
            Page.VOICE -> item { VoiceSettings(settings) }
            Page.AGENT -> item { AgentSettings(settings) }
            Page.ROUTES -> item { RouteSettings(settings) }
            Page.MODELS -> modelItems(settings, context, translationOnly = !agentEnabled)
            Page.PERFORMANCE -> item { PerformanceSettings(settings) }
            Page.BACKUP -> item { BackupSettings(settings) }
            Page.SETUP -> item { Setup(agentEnabled, askPermissions) }
            Page.LOG -> {
                if (log.isEmpty()) item { Text("翻訳や依頼の記録はまだありません。") }
                else item {
                    var confirm by remember { mutableStateOf(false) }
                    SetupRow("全${log.size}件", "消す") { confirm = true }
                    if (confirm) Confirm("記録を消しますか？", "表示中の記録をすべて消します。", "消す",
                        { confirm = false }) { confirm = false; AppState.clear() }
                }
                items(log.reversed()) { line ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text("${line.time}  ${line.kind}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(line.text)
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslationSettings(settings: Settings) {
    Toggle("訳す先の言語で話された声は訳さない（読み上げもしない）", settings.skipOwnLanguage) { settings.skipOwnLanguage = it }
    Choice(
        "日本語の文体",
        listOf("指定なし" to null, "常体（だ・である）" to PlamoPrompt.Form.PLAIN, "敬体（です・ます）" to PlamoPrompt.Form.POLITE),
        settings.form,
    ) { settings.form = it }
    NumberField("前の訳をいくつ参考にするか", settings.historyTurns) { settings.historyTurns = it.coerceIn(0, 8) }
    Choice(
        "話し終わりとみなす無音（端末の翻訳）",
        listOf(300, 400, 500, 700, 1000).map { ms -> "%.1f秒".format(ms / 1000f) + (if (ms == 500) "（標準）" else "") to ms },
        settings.segmentSilenceMs,
    ) { settings.segmentSilenceMs = it }
    Text(
        "短くすると早く訳し始めますが、文の途中の息つぎで切れやすくなります。次に翻訳を始めたときから効きます。",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    TextArea("場面の説明（任意）", settings.context) { settings.context = it }
    TextArea("用語集（1行に「原語 => 訳語」）", settings.glossary) { settings.glossary = it }
}

@Composable
private fun VoiceSettings(settings: Settings) {
    val context = LocalContext.current
    val speaker = remember { Speaker(context) { Loudness.speechDb(settings) } }
    DisposableEffect(Unit) { onDispose { speaker.release() } }
    Text(
        "翻訳中は、メガネのマイクで聞き、訳も通話の経路で読み上げます。メガネの通話経路を開けないときだけ、スマホのマイクと音楽の経路を使います。",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Toggle("訳をメガネで読み上げる", settings.speakTranslation) { settings.speakTranslation = it }
    Choice("読み上げる声", VoiceMode.entries.map { it.label to it }, settings.voiceMode) { settings.voiceMode = it }
    // スライダーを離すと、その設定で試しに読み上げる
    fun sample() {
        val texts = mapOf(
            "ja" to "これは読み上げの試しです。会議は来週の月曜日に変更されました。",
            "en" to "This is a sample of the voice. The meeting has been moved to next Monday.",
        )
        val lang = if (settings.targetLang in texts) settings.targetLang else "en"
        val gender = when (settings.voiceMode) {
            VoiceMode.MALE -> VoiceGender.MALE
            VoiceMode.ENGINE_DEFAULT -> null
            else -> VoiceGender.FEMALE
        }
        speaker.speak(texts.getValue(lang), lang, flush = true, gender = gender, rate = settings.speechRate / 100f)
    }
    PercentSlider("訳を読み上げる速さ", settings.speechRate, Speaker.MIN_RATE..Speaker.MAX_RATE, "100% が端末の標準") {
        settings.speechRate = it; sample()
    }
    PercentSlider(
        "訳の声が溜まったときに追いつく最大の速さ",
        settings.catchUpRate,
        Settings.MIN_CATCH_UP_RATE..Settings.MAX_CATCH_UP_RATE,
        "翻訳（オンラインでも端末でも）で訳の声が溜まったら、捨てずにこの速さへ一気に切り替え、追いついたら上の速さに戻す（声の高さは変えない。端末の読み上げでは文の区切りで切り替える）。上の速さ以下にすると速めない",
    ) { settings.catchUpRate = it }
    PercentSlider("読み上げの音量", settings.speechVolume, 0..Speaker.MAX_VOLUME, "100% で端末のメディア音量のまま") {
        settings.speechVolume = it; sample()
    }
    Toggle("周りがうるさいときは読み上げを自動で大きくする", settings.autoVolume) { settings.autoVolume = it }
    PercentSlider("自動で大きくする強さ", settings.autoVolumeStrength, 0..100, "100% でうるさい場所なら最大 +12dB") {
        settings.autoVolumeStrength = it
    }
    val reading by Loudness.reading.collectAsState()
    Text(
        reading?.let { "いまの周りの音: %.0f dB（自動で +%.1f dB）".format(it.noiseDb, it.boostDb) }
            ?: "周りの音は、翻訳中にマイクの音から測ります。手動の音量に上乗せし、全体は +12dB までです。",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    TextButton(onClick = {
        sample()
        if (settings.voiceMode == VoiceMode.MATCH_SPEAKER) {
            AppState.add("読み上げ", "話している人に合わせる設定では、声の特徴と高さから女性・男性の声を選びます（試しは女性の声）")
        }
    }) { Text("読み上げを試す") }
}

@Composable
private fun AgentSettings(settings: Settings) {
    Choice("エージェントに話すマイク", MicSource.entries.map { it.label to it }, settings.agentMic) { settings.agentMic = it }
    Toggle("ロック画面のままでもメガネから呼べる", settings.showWhenLocked) { settings.showWhenLocked = it }
    Toggle("スマホのマイクで聞くときもメガネの呼び出しに応える（次のダブルタップを5秒待たずに受け付ける）", settings.ackHeadsetWithPhoneMic) {
        settings.ackHeadsetWithPhoneMic = it
    }
    Toggle("返事を読み上げる", settings.speakAgentReply) { settings.speakAgentReply = it }
    Toggle("自動操作のあとホーム画面に戻す", settings.automationGoHome) { settings.automationGoHome = it }
    NumberField("自動操作で返事を待つ秒数", settings.automationTimeoutSec) { settings.automationTimeoutSec = it.coerceAtLeast(10) }
    Toggle("再生ボタンでエージェントを呼ぶ（音楽アプリより優先される）", settings.mediaButtonForAgent) {
        settings.mediaButtonForAgent = it
        CompanionService.running?.refreshMediaSession()
    }
}

@Composable
private fun RouteSettings(settings: Settings) {
    Choice("呼びかけがないときの宛先", AgentTarget.entries.map { it.label to it }, settings.defaultTarget) {
        settings.defaultTarget = it
    }
    for (t in AgentTarget.entries) {
        TextArea("${t.label}の呼び名を足す（読点で区切る。この端末にだけ保存）", settings.extraNames(t)) { settings.setExtraNames(t, it) }
    }
    for (t in AgentTarget.entries) {
        if (t == AgentTarget.MUSE) {
            Text("Muse は Messenger で宛先を確認して送信してください。")
            continue
        }
        Choice("${t.label}への届け方", AgentRoute.entries.map { it.label to it }, settings.route(t)) {
            settings.setRoute(t, it)
        }
    }
    TextArea("Termux の受け口スクリプト", settings.termuxScript) { settings.termuxScript = it }
}

@OptIn(ExperimentalLayoutApi::class)
private fun androidx.compose.foundation.lazy.LazyListScope.modelItems(
    settings: Settings,
    context: Context,
    translationOnly: Boolean = false,
) {
    item {
        val modelStatus by ModelJobs.status.collectAsState()
        fun named(list: List<ModelSpec>) = list.map { "${it.label}${shortStatus(modelStatus[it.id])}" to it.id }
        Choice("翻訳の書き起こし", named(ModelCatalog.ASR), settings.translateAsrModel) { settings.translateAsrModel = it }
        if (!translationOnly) {
            Choice("エージェントの書き起こし", named(ModelCatalog.ASR), settings.agentAsrModel) { settings.agentAsrModel = it }
        }
        Choice("翻訳モデル", named(ModelCatalog.TRANSLATORS), settings.translatorModel) { settings.translatorModel = it }
        Text(
            "選んだモデルがまだ使えないときは、同じ種類で保存済みのものを使って翻訳を始めます。",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    item {
        val modelStatus by ModelJobs.status.collectAsState()
        val downloading = ModelCatalog.ALL.filter { modelStatus[it.id] is ModelStatus.Downloading }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = {
                // 押した時点の選択を読む（画面を描いたときの選択ではなく）
                val selected = listOfNotNull(
                    ModelCatalog.VAD,
                    ModelCatalog.byId(settings.translateAsrModel),
                    ModelCatalog.byId(settings.translatorModel),
                    if (translationOnly) null else ModelCatalog.byId(settings.agentAsrModel),
                    // 読み上げの声を話している人に合わせるときは、声の男女を見分けるモデルも取る
                    ModelCatalog.SPEAKER_VOICE.takeIf { settings.voiceMode == VoiceMode.MATCH_SPEAKER },
                )
                val n = ModelJobs.downloadAll(context, selected)
                AppState.add("モデル", if (n == 0) "選んでいるモデルはどれも保存済みか取得中です" else "選んでいるモデル${n}件の取得を頼みました")
            }) { Text(if (translationOnly) "翻訳に必要なモデルをダウンロード" else "選んでいるモデルをまとめて取得") }
            if (downloading.isNotEmpty()) {
                var confirm by remember { mutableStateOf(false) }
                TextButton(onClick = { confirm = true }) { Text("取得中をすべて取り消す") }
                if (confirm) Confirm(
                    "取得中の${downloading.size}件をすべて取り消しますか？",
                    "終わったファイルは残り、途中のファイルは消えます。",
                    "取り消す", { confirm = false },
                ) { confirm = false; downloading.forEach { ModelJobs.cancel(context, it) } }
            }
        }
        Text(
            "取得は Wi-Fi のときだけ進みます。画面を閉じても続き、終わると通知に出ます。",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    items(ModelCatalog.ALL, key = { it.id }) { spec ->
        val modelStatus by ModelJobs.status.collectAsState()
        val modelBusy by ModelJobs.busy.collectAsState()
        ModelRow(spec, modelStatus[spec.id], modelBusy[spec.id])
    }
}

@Composable
private fun PerformanceSettings(settings: Settings) {
    NumberField("書き起こしのスレッド数", settings.asrThreads) { settings.asrThreads = it.coerceIn(1, 8) }
    NumberField("翻訳のスレッド数", settings.llmThreads) { settings.llmThreads = it.coerceIn(1, 8) }
    Toggle("翻訳を止めたら翻訳のモデルをメモリから外す（次に始めるとき読み込みに数秒かかる）", settings.releaseTranslateModelsOnStop) {
        settings.releaseTranslateModelsOnStop = it
    }
    if (settings.agentEnabled) NumberField("エージェント用モデルを外すまでの分（0で外さない）", settings.unloadAgentAsrAfterMin) {
        settings.unloadAgentAsrAfterMin = it.coerceAtLeast(0)
    }
}

@Composable
private fun Setup(agentEnabled: Boolean, askPermissions: () -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 画面が見えているあいだだけ、1秒ごとに権限を読み直す（裏に回ったら止める）
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                tick++
                delay(1000)
            }
        }
    }
    val micOk = granted(context, Manifest.permission.RECORD_AUDIO).also { tick }
    val notifyOk = android.os.Build.VERSION.SDK_INT < 33 || granted(context, Manifest.permission.POST_NOTIFICATIONS).also { tick }
    val btOk = granted(context, Manifest.permission.BLUETOOTH_CONNECT).also { tick }
    SetupRow(
        if (micOk && notifyOk && btOk) "マイク・通知・Bluetooth: 許可済み"
        else "マイク・通知・Bluetooth: " + listOfNotNull(
            "マイク".takeIf { !micOk }, "通知".takeIf { !notifyOk }, "Bluetooth".takeIf { !btOk },
        ).joinToString("・") + "がまだ",
        "許可する",
    ) { askPermissions() }
    SetupRow("許可を断ったあと、もう尋ねられないとき", "アプリの設定を開く") {
        context.startActivity(
            Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        )
    }
    SetupRow("電池の最適化から外す（MagicOS で止められないように）", "設定を開く") {
        context.startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
    if (agentEnabled) {
        val auto = automationEnabled(context).also { tick }
        val termux = TermuxBridge.installed(context)
        val termuxOk = TermuxBridge.permitted(context).also { tick }
        SetupRow(if (auto) "自動操作: 有効" else "自動操作: 無効（ユーザー補助で有効に）", "設定を開く") {
            context.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        SetupRow(
            when { !termux -> "Termux: 未導入"; !termuxOk -> "Termux: 権限がまだ"; else -> "Termux: 使えます" },
            "権限を許可",
        ) { askPermissions() }
        val overlay = AndroidSettings.canDrawOverlays(context).also { tick }
        SetupRow(
            "他のアプリの上に表示: ${if (overlay) "許可済み" else "まだ"}（渡すだけの経路で直接開くため）",
            "設定を開く",
        ) {
            context.startActivity(
                Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
            )
        }
    }
    SetupRow("常駐を終える", "終了") { CompanionService.send(context, CompanionService.ACTION_QUIT) }
}

@Composable
private fun TypedCommand(context: Context, mode: Mode) {
    var text by rememberSaveable { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text, onValueChange = { text = it },
            modifier = Modifier.weight(1f),
            placeholder = { Text("文字で依頼する") },
        )
        Spacer(Modifier.width(8.dp))
        TextButton(enabled = text.isNotBlank() && (mode == Mode.IDLE || mode == Mode.TRANSLATING), onClick = {
            if (text.isNotBlank()) {
                CompanionService.send(context, CompanionService.ACTION_SEND_TEXT, text); text = ""
            }
        }) { Text("送る") }
    }
}

@Composable
internal fun Section(title: String) {
    Text(title, Modifier.padding(top = 14.dp, bottom = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary)
}

private fun shortStatus(st: ModelStatus?): String = when (st) {
    is ModelStatus.Ready -> "（保存済み）"
    is ModelStatus.Downloading -> "（取得中 ${(st.fraction * 100).toInt()}%）"
    is ModelStatus.Failed -> "（取得に失敗）"
    else -> ""
}

/**
 * モデル1つの行。右のボタンは「取得」だけで、取り消しと削除は左下に分けて置き、確かめてから行う
 * （「取得」を続けて押しても、取り消しや削除に当たらないように）。
 */
@Composable
internal fun ModelRow(spec: ModelSpec, status: ModelStatus?, busy: String?) {
    val context = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var confirm by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(spec.label)
                Text(
                    when (status) {
                        is ModelStatus.Ready -> "保存済み（${status.bytes / 1_000_000}MB）"
                        is ModelStatus.Downloading -> "取得中 ${(status.fraction * 100).toInt()}%" + (status.note?.let { "・$it" } ?: "")
                        is ModelStatus.Failed -> "取得に失敗しました: ${status.reason}"
                        null -> "確認しています"
                        else -> spec.note
                    },
                    fontSize = 12.sp,
                    color = if (status is ModelStatus.Failed) MaterialTheme.colorScheme.error else muted,
                )
            }
            val canGet = status is ModelStatus.Absent || status is ModelStatus.Failed
            if (status !is ModelStatus.Ready && status !is ModelStatus.Downloading) {
                TextButton(enabled = busy == null && canGet, onClick = { ModelJobs.download(context, spec) }) {
                    Text(busy ?: if (status is ModelStatus.Failed) "もう一度取得" else "取得")
                }
            } else if (busy != null) {
                Text(busy, fontSize = 12.sp, color = muted)
            }
        }
        if (status is ModelStatus.Downloading) {
            LinearProgressIndicator(progress = { status.fraction }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            TextButton(enabled = busy == null, onClick = { confirm = "cancel" }) { Text("取得を取り消す") }
        }
        if (status is ModelStatus.Ready) {
            TextButton(enabled = busy == null, onClick = { confirm = "delete" }) { Text("端末から消す") }
        }
    }
    when (confirm) {
        "cancel" -> Confirm("${spec.label} の取得を取り消しますか？", "終わったファイルは残り、途中のファイルは消えます。", "取り消す", { confirm = null }) {
            confirm = null; ModelJobs.cancel(context, spec)
        }
        "delete" -> Confirm("${spec.label} を端末から消しますか？", "使うにはもう一度取得が必要です。", "消す", { confirm = null }) {
            confirm = null; ModelJobs.delete(context, spec)
        }
    }
}

@Composable
internal fun Confirm(title: String, body: String, ok: String, dismiss: () -> Unit, onOk: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onOk) { Text(ok) } },
        dismissButton = { TextButton(onClick = dismiss) { Text("やめる") } },
    )
}

@Composable
internal fun PercentSlider(label: String, initial: Int, range: IntRange, hint: String, onDone: (Int) -> Unit) {
    var v by remember { mutableIntStateOf(initial.coerceIn(range)) }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text("$label: $v%")
        Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(
            value = v.toFloat(),
            onValueChange = { v = ((it / 10).roundToInt() * 10).coerceIn(range) },
            onValueChangeFinished = { onDone(v) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first) / 10 - 1,
        )
    }
}

@Composable
internal fun SetupRow(label: String, action: String, onClick: () -> Unit) {
    // 文字を大きくしても項目名が潰れないよう、右のボタンは幅の半分までに抑えて折り返す
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        TextButton(onClick = onClick, modifier = Modifier.weight(1f, fill = false)) { Text(action, textAlign = TextAlign.End) }
    }
}

@Composable
internal fun Toggle(label: String, initial: Boolean, onChange: (Boolean) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    Row(Modifier.fillMaxWidth().toggleable(v, role = Role.Switch, onValueChange = { v = it; onChange(it) })
        .heightIn(min = 52.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = v, onCheckedChange = null)
    }
}

@Composable
internal fun NumberField(label: String, initial: Int, onChange: (Int) -> Unit) {
    var v by remember { mutableStateOf(initial.toString()) }
    FieldLabel(label)
    OutlinedTextField(
        value = v,
        onValueChange = { s -> v = s.filter { it.isDigit() }.take(4); v.toIntOrNull()?.let(onChange) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
    )
}

@Composable
internal fun TextArea(label: String, initial: String, onChange: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    FieldLabel(label)
    OutlinedTextField(
        value = v, onValueChange = { v = it; onChange(it) },
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
    )
}

/**
 * 入力欄の名前は欄の上に普通の文字で置く（欄の枠に浮かべる形だと、文字を大きくしたとき折り返して上の行に重なる）。
 */
@Composable
private fun FieldLabel(label: String) {
    Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
}

@Composable
internal fun <T> Choice(label: String, options: List<Pair<String, T>>, initial: T, onChange: (T) -> Unit) {
    var current by remember(initial) { mutableStateOf(initial) }
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        // 選んだ値は幅の半分までにして折り返す（長い値で項目名が1文字幅に潰れないように）
        Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.End) {
            TextButton(onClick = { open = true }) {
                Text(options.firstOrNull { it.second == current }?.first ?: "—",
                    Modifier.weight(1f, fill = false), textAlign = TextAlign.End)
                Symbol("M7 10 L12 15 L17 10")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for ((name, value) in options) {
                    DropdownMenuItem(text = { Text(name) }, onClick = {
                        current = value; open = false; onChange(value)
                    })
                }
            }
        }
    }
}

@Composable
private fun LanguagePair(settings: Settings) {
    var source by remember { mutableStateOf(settings.sourceLang) }
    var target by remember { mutableStateOf(settings.targetLang) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 300.dp || LocalDensity.current.fontScale > 1.35f
        val swap: @Composable () -> Unit = {
            IconButton(
                modifier = Modifier.semantics { contentDescription = "言語を入れ替える" },
                onClick = {
                    val oldSource = source
                    source = target
                    target = oldSource
                    settings.sourceLang = source
                    settings.targetLang = target
                },
            ) {
                Symbol(if (stacked) "M8 20 V4 L4 8 M16 4 V20 L20 16" else "M3 8 H21 L17 4 M21 16 H3 L7 20")
            }
        }
        if (stacked) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                LanguageMenu("相手の言葉", source, Modifier.fillMaxWidth()) { source = it; settings.sourceLang = it }
                swap()
                LanguageMenu("訳す先", target, Modifier.fillMaxWidth()) { target = it; settings.targetLang = it }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LanguageMenu("相手の言葉", source, Modifier.weight(1f)) { source = it; settings.sourceLang = it }
                swap()
                LanguageMenu("訳す先", target, Modifier.weight(1f)) { target = it; settings.targetLang = it }
            }
        }
    }
}

@Composable
private fun LanguageMenu(label: String, code: String, modifier: Modifier, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(modifier.clickable(role = Role.Button) { open = true }.padding(vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Languages.byPlamo(code).label, Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleLarge)
            Symbol("M7 10 L12 15 L17 10")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Languages.ALL.forEach { language ->
                DropdownMenuItem(text = { Text(language.label) }, onClick = {
                    select(language.plamo)
                    open = false
                })
            }
        }
    }
}
