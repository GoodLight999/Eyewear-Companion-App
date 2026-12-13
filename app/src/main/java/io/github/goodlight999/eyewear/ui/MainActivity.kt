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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.goodlight999.eyewear.AgentRoute
import io.github.goodlight999.eyewear.AppState
import io.github.goodlight999.eyewear.MicSource
import io.github.goodlight999.eyewear.Mode
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.agent.AppAutomationService
import io.github.goodlight999.eyewear.agent.TermuxBridge
import io.github.goodlight999.eyewear.core.AgentTarget
import io.github.goodlight999.eyewear.core.Languages
import io.github.goodlight999.eyewear.core.PlamoPrompt
import io.github.goodlight999.eyewear.model.ModelCatalog
import io.github.goodlight999.eyewear.model.ModelManager
import io.github.goodlight999.eyewear.model.ModelSpec
import io.github.goodlight999.eyewear.service.CompanionService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = Settings(this)
        val models = ModelManager(this)
        setContent {
            EyewearTheme {
                MainScreen(
                    settings = settings,
                    models = models,
                    askPermissions = {
                        permissions.launch(
                            arrayOf(
                                Manifest.permission.RECORD_AUDIO,
                                Manifest.permission.POST_NOTIFICATIONS,
                                Manifest.permission.BLUETOOTH_CONNECT,
                                TermuxBridge.PERMISSION,
                            )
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

@Composable
private fun MainScreen(settings: Settings, models: ModelManager, askPermissions: () -> Unit) {
    val context = LocalContext.current
    val mode by AppState.mode.collectAsState()
    val status by AppState.status.collectAsState()
    val log by AppState.log.collectAsState()
    val scope = rememberCoroutineScope()
    val checkingModels = remember { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }

    LazyColumn(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Text("Eyewear Companion", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Text(
                when (mode) {
                    Mode.IDLE -> "待機中"
                    Mode.TRANSLATING -> "翻訳中"
                    Mode.AGENT_LISTENING -> "聞いています"
                    Mode.AGENT_WAITING -> "返事を待っています"
                } + if (status.isNotBlank() && mode != Mode.IDLE) "　$status" else "",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = {
                    CompanionService.send(
                        context,
                        if (mode == Mode.TRANSLATING) CompanionService.ACTION_TRANSLATE_STOP else CompanionService.ACTION_TRANSLATE_START,
                    )
                }) { Text(if (mode == Mode.TRANSLATING) "翻訳を止める" else "翻訳を始める") }
                OutlinedButton(onClick = { CompanionService.send(context, CompanionService.ACTION_AGENT) }) {
                    Text(if (mode == Mode.AGENT_LISTENING || mode == Mode.AGENT_WAITING) "依頼の処理を止める" else "エージェントに話す")
                }
            }
        }

        item { TypedCommand(context, mode) }
        item(key = "eyewear") { GlassesPanel(settings) }

        item { Section("翻訳") }
        item {
            LanguagePicker("相手の言葉", settings.sourceLang) { settings.sourceLang = it }
            LanguagePicker("訳す先", settings.targetLang) { settings.targetLang = it }
            Choice(
                "日本語の文体",
                listOf("指定なし" to null, "常体（だ・である）" to PlamoPrompt.Form.PLAIN, "敬体（です・ます）" to PlamoPrompt.Form.POLITE),
                settings.form,
            ) { settings.form = it }
            Choice("翻訳で聞くマイク", MicSource.entries.map { it.label to it }, settings.translateMic) { settings.translateMic = it }
            Toggle("訳をメガネで読み上げる", settings.speakTranslation) { settings.speakTranslation = it }
            Toggle("読み上げ中は聞き取りを止める", settings.muteWhileSpeaking) { settings.muteWhileSpeaking = it }
            NumberField("前の訳をいくつ参考にするか", settings.historyTurns) { settings.historyTurns = it.coerceIn(0, 8) }
            TextArea("場面の説明（任意）", settings.context) { settings.context = it }
            TextArea("用語集（1行に「原語 => 訳語」）", settings.glossary) { settings.glossary = it }
        }

        item { Section("エージェント") }
        item {
            Choice("呼びかけがないときの宛先", AgentTarget.entries.map { it.label to it }, settings.defaultTarget) {
                settings.defaultTarget = it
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
            TextArea("Termux の受け口スクリプト", settings.termuxScript) { settings.termuxScript = it }
        }


        item { Section("モデル（端末に保存）") }
        items(ModelCatalog.ALL, key = { it.id }) { spec ->
            // 行が画面外に出ても、取得の確認と登録は続ける。
            ModelRow(models, spec, tick, checkingModels.containsKey(spec.id)) {
                if (checkingModels.put(spec.id, true) == null) {
                    scope.launch {
                        try {
                            models.download(spec, wifiOnly = true).forEach { AppState.add("モデル", it) }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppState.add("取得失敗", e.message.orEmpty())
                        } finally {
                            checkingModels.remove(spec.id)
                        }
                    }
                }
            }
        }
        item {
            Choice("翻訳の書き起こし", ModelCatalog.ASR.map { it.label to it.id }, settings.translateAsrModel) { settings.translateAsrModel = it }
            Choice("エージェントの書き起こし", ModelCatalog.ASR.map { it.label to it.id }, settings.agentAsrModel) { settings.agentAsrModel = it }
            Choice("翻訳モデル", ModelCatalog.TRANSLATORS.map { it.label to it.id }, settings.translatorModel) { settings.translatorModel = it }
            NumberField("書き起こしのスレッド数", settings.asrThreads) { settings.asrThreads = it.coerceIn(1, 8) }
            NumberField("翻訳のスレッド数", settings.llmThreads) { settings.llmThreads = it.coerceIn(1, 8) }
            NumberField("エージェント用モデルを外すまでの分（0で外さない）", settings.unloadAgentAsrAfterMin) {
                settings.unloadAgentAsrAfterMin = it.coerceAtLeast(0)
            }
        }

        item { Section("準備") }
        item {
            val auto = automationEnabled(context).also { tick }
            val termux = TermuxBridge.installed(context)
            val termuxOk = TermuxBridge.permitted(context).also { tick }
            SetupRow("マイク・通知・Termux の権限", "許可する") { askPermissions() }
            SetupRow(if (auto) "自動操作: 有効" else "自動操作: 無効（ユーザー補助で有効に）", "設定を開く") {
                context.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            SetupRow(
                when { !termux -> "Termux: 未導入"; !termuxOk -> "Termux: 権限がまだ"; else -> "Termux: 使えます" },
                "権限を許可",
            ) { askPermissions() }
            SetupRow("電池の最適化から外す（MagicOS で止められないように）", "設定を開く") {
                context.startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
            SetupRow("他のアプリの上に表示（渡すだけの経路で直接開くため）", "設定を開く") {
                context.startActivity(
                    Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                )
            }
            SetupRow("診断（実機で動きを確かめる）", "開く") {
                context.startActivity(Intent(context, DiagnosticsActivity::class.java))
            }
            SetupRow("常駐を終える", "終了") { CompanionService.send(context, CompanionService.ACTION_QUIT) }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Section("記録")
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { AppState.clear() }) { Text("消す") }
            }
        }
        items(log.reversed()) { line ->
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text("${line.time}  ${line.kind}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(line.text)
            }
        }
        item { Spacer(Modifier.height(40.dp)) }
    }
}

@Composable
private fun TypedCommand(context: Context, mode: Mode) {
    var text by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text, onValueChange = { text = it },
            modifier = Modifier.weight(1f),
            label = { Text("文字で頼む（例: クロード、明日の予定を整理して）") },
        )
        Spacer(Modifier.width(8.dp))
        TextButton(enabled = mode == Mode.IDLE || mode == Mode.TRANSLATING, onClick = {
            if (text.isNotBlank()) {
                CompanionService.send(context, CompanionService.ACTION_SEND_TEXT, text); text = ""
            }
        }) { Text("送る") }
    }
}

@Composable
internal fun Section(title: String) {
    Column {
        Spacer(Modifier.height(8.dp))
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
internal fun ModelRow(models: ModelManager, spec: ModelSpec, tick: Int, checking: Boolean, onDownload: () -> Unit) {
    val ready = models.isReady(spec).also { tick }
    val progress = models.progress(spec).also { tick }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(spec.label)
                Text(
                    if (ready) "保存済み（${models.usedBytes(spec) / 1_000_000}MB）" else spec.note,
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when {
                progress != null -> Text("${(progress * 100).toInt()}%")
                ready -> TextButton(onClick = { models.delete(spec) }) { Text("消す") }
                else -> TextButton(enabled = !checking, onClick = onDownload) {
                    Text(if (checking) "確認中" else "取得")
                }
            }
        }
        if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun SetupRow(label: String, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        TextButton(onClick = onClick) { Text(action) }
    }
}

@Composable
internal fun Toggle(label: String, initial: Boolean, onChange: (Boolean) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = v, onCheckedChange = { v = it; onChange(it) })
    }
}

@Composable
internal fun NumberField(label: String, initial: Int, onChange: (Int) -> Unit) {
    var v by remember { mutableStateOf(initial.toString()) }
    OutlinedTextField(
        value = v,
        onValueChange = { s -> v = s.filter { it.isDigit() }.take(4); v.toIntOrNull()?.let(onChange) },
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun TextArea(label: String, initial: String, onChange: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    OutlinedTextField(
        value = v, onValueChange = { v = it; onChange(it) },
        label = { Text(label) }, modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun <T> Choice(label: String, options: List<Pair<String, T>>, initial: T, onChange: (T) -> Unit) {
    var current by remember { mutableStateOf(initial) }
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Column {
            TextButton(onClick = { open = true }) {
                Text(options.firstOrNull { it.second == current }?.first ?: "—")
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
internal fun LanguagePicker(label: String, initial: String, onChange: (String) -> Unit) {
    Choice(label, Languages.ALL.map { it.label to it.plamo }, initial, onChange)
}
