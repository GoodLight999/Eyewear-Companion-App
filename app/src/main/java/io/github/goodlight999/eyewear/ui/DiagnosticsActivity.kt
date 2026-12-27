package io.github.goodlight999.eyewear.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.goodlight999.eyewear.AppState
import io.github.goodlight999.eyewear.GlassesMicMethod
import io.github.goodlight999.eyewear.MicSource
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.agent.AppAutomationService
import io.github.goodlight999.eyewear.agent.TermuxBridge
import io.github.goodlight999.eyewear.audio.AudioCapture
import io.github.goodlight999.eyewear.bt.HeadsetLink
import io.github.goodlight999.eyewear.glasses.GlassesController
import io.github.goodlight999.eyewear.glasses.GlassesLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * 実機が届いてから確かめる点を、その場で調べるための画面。
 * どれも押したときだけ動き、結果は画面と端末の中にだけ残す。
 */
class DiagnosticsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { EyewearTheme { DiagnosticsScreen(Settings(this)) } }
    }

    override fun onDestroy() {
        AppState.setInputTest(false)
        super.onDestroy()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiagnosticsScreen(settings: Settings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val out = remember { mutableStateListOf<String>() }
    var busy by remember { mutableStateOf(false) }
    val inputTest by AppState.inputTest.collectAsState()
    val log by AppState.log.collectAsState()
    val glasses by GlassesController.state.collectAsState()
    DisposableEffect(Unit) { onDispose { AppState.setInputTest(false) } }

    fun say(line: String) { out += line }
    fun job(title: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        say("── $title")
        scope.launch {
            runCatching { block() }.onFailure { say("失敗: ${it.message}") }
            busy = false
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            PageTitle("診断") { (context as? android.app.Activity)?.finish() }
            Text(
                "${Build.MANUFACTURER} ${Build.MODEL}・Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）・${Build.DISPLAY}",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item { Section("1. メガネからの呼び出し") }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("入力テスト（呼び出しを記録するだけで、エージェントは起こさない）", Modifier.weight(1f))
                Switch(checked = inputTest, onCheckedChange = { AppState.setInputTest(it) })
            }
            Text(
                "オンにしてから、メガネの左右をダブルタップ・スワイプ・長押ししてください。届いた種類と間隔が下に出ます。" +
                    "音楽を流しているときと止めているとき、ロック中と解除中で試すと違いが分かります。",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val inputs = log.filter { it.kind == "入力" }.takeLast(12)
            for (l in inputs) Text("${l.time}  ${l.text}", fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { job("音声コマンドの受け先") { voiceCommandHandlers(context).forEach(::say) } }) {
                    Text("受け先を調べる")
                }
                OutlinedButton(onClick = {
                    context.startActivity(Intent(AndroidSettings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                }) { Text("既定のアプリ設定") }
            }
        }

        item { Section("2. Bluetooth とマイク") }
        item {
            OutlinedButton(enabled = !busy, onClick = { job("Bluetooth") { bluetoothInfo(context, settings).forEach(::say) } }) {
                Text("つながっている機器を調べる")
            }
            Text("3秒ずつ録って、音の大きさとマイクが開くまでの時間を測ります。録っているあいだ話してください。", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(enabled = !busy, onClick = { job("スマホのマイク") { say(micTest(context, MicSource.PHONE, GlassesMicMethod.AUTO, settings)) } }) {
                    Text("スマホ")
                }
                for (m in GlassesMicMethod.entries) {
                    OutlinedButton(enabled = !busy, onClick = { job("メガネのマイク（${m.label}）") { say(micTest(context, MicSource.GLASSES, m, settings)) } }) {
                        Text(when (m) { GlassesMicMethod.AUTO -> "メガネ自動"; GlassesMicMethod.VOICE_RECOGNITION -> "音声認識"; GlassesMicMethod.COMMUNICATION -> "通話経路" })
                    }
                }
            }
        }

        item { Section("3. メガネの制御経路（生データ）") }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(enabled = !glasses.busy, onClick = { GlassesController.readAll(context, detail = true) }) { Text("読む（${settings.glassesProfile.name}）") }
                TextButton(onClick = { GlassesController.clearRaw() }) { Text("消す") }
            }
            if (glasses.lastResult.isNotBlank()) Text(glasses.lastResult, fontSize = 13.sp)
            for (l in glasses.raw.takeLast(40)) Text(l, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }

        if (settings.agentEnabled) {
            item { Section("4. 公式アプリの画面（自動操作用）") }
            item {
                Text("押してから5秒以内に ChatGPT・Claude・Gemini・Meta AI のどれかを開いてください。その画面の部品の並びを端末に保存します。",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(enabled = !busy, onClick = {
                    job("画面の記録") {
                        val svc = AppAutomationService.instance ?: run { say("自動操作が無効です（ユーザー補助で有効にしてください）"); return@job }
                        for (i in 5 downTo 1) { say("あと $i 秒"); delay(1000) }
                        val dump = svc.dumpActiveWindow()
                        val f = saveText(context, "screen", dump)
                        say("保存しました: ${f.name}（${dump.lines().size}行）")
                        dump.lines().take(30).forEach(::say)
                    }
                }) { Text("5秒後に記録") }
            }

            item { Section("5. Termux") }
            item {
                OutlinedButton(enabled = !busy, onClick = {
                    job("Termux") {
                        if (!TermuxBridge.installed(context)) { say("Termux が入っていません"); return@job }
                        if (!TermuxBridge.permitted(context)) { say("Termux を動かす権限がまだです"); return@job }
                        val r = TermuxBridge.runCommand(
                            context, TermuxBridge.BASH,
                            arrayOf("-lc", "for c in claude codex gemini proot-distro; do printf '%s: ' \"\$c\"; command -v \"\$c\" || echo なし; done; ls -l ~/bin/eyewear-ask 2>&1; echo ok"),
                            20_000,
                        )
                        r.error?.let { say("エラー: $it") }
                        (r.stdout + r.stderr).lines().filter { it.isNotBlank() }.forEach(::say)
                        say("終了コード: ${r.exitCode}")
                    }
                }) { Text("CLI があるか調べる") }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Section("結果")
                Spacer(Modifier.weight(1f))
                TextButton(onClick = {
                    val all = buildString {
                        appendLine("${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} / ${Build.DISPLAY}")
                        out.forEach(::appendLine)
                        appendLine("── 記録"); log.forEach { appendLine("${it.time} ${it.kind} ${it.text}") }
                        appendLine("── 制御経路"); glasses.raw.forEach(::appendLine)
                    }
                    val f = saveText(context, "diagnostics", all)
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("診断", all))
                    say("コピーして保存しました: ${f.name}")
                }) { Text("コピー") }
                TextButton(onClick = { out.clear() }) { Text("消す") }
            }
        }
        items(out.toList()) { Text(it, fontSize = 13.sp) }
        item { Spacer(Modifier.height(40.dp)) }
    }
}

private fun saveText(context: Context, prefix: String, text: String): File {
    val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "diagnostics").apply { mkdirs() }
    val name = "$prefix-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.JAPAN).format(Date())}.txt"
    return File(dir, name).apply { writeText(text) }
}

/** VOICE_COMMAND を受け取れるアプリと、今の既定。メガネのダブルタップはこれに届く。 */
@Suppress("DEPRECATION")
private fun voiceCommandHandlers(context: Context): List<String> {
    val pm = context.packageManager
    val out = ArrayList<String>()
    for (action in listOf(Intent.ACTION_VOICE_COMMAND, Intent.ACTION_ASSIST)) {
        val i = Intent(action)
        val all = pm.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY)
        out += "$action を受け取れるアプリ: ${all.size}個"
        all.forEach { out += "・${it.loadLabel(pm)}（${it.activityInfo.packageName}）" }
        val def = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        out += when {
            def == null -> "既定: なし"
            def.packageName == context.packageName -> "既定: このアプリ"
            def.packageName == "android" || def.name.contains("Resolver") -> "既定: 決まっていません（毎回選ぶ画面が出ます。このアプリで「常に」を選んでください）"
            else -> "既定: ${def.packageName}（このアプリにするには、そのアプリの既定を解除してください）"
        }
    }
    return out
}

@SuppressLint("MissingPermission")
private suspend fun bluetoothInfo(context: Context, settings: Settings): List<String> {
    val out = ArrayList<String>()
    val link = HeadsetLink(context)
    try {
        if (!link.hasPermission()) return listOf("近くのデバイスの権限がありません")
        val dev = link.glasses(settings.glassesAddress)
        if (dev == null) {
            out += "通話用（HFP）でつながっているメガネはありません"
        } else {
            out += "通話用（HFP）: ${runCatching { dev.name }.getOrNull()}（${dev.address}）"
            out += "音声認識モードに対応: ${when (link.voiceRecognitionSupported(dev)) { true -> "はい"; false -> "いいえ"; null -> "不明" }}"
            out += "マイクの経路が開いている: ${if (link.audioConnected(dev)) "はい" else "いいえ"}"
        }
        val bonded = GlassesLink(context).findGlasses(settings.glassesAddress)
        out += "ペアリング済みのメガネ: ${bonded?.let { "${runCatching { it.name }.getOrNull()}（${it.address}）" } ?: "見つかりません"}"
    } finally {
        link.release()
    }
    return out
}

/** 3秒録って、音の大きさ（dBFS）とマイクが開くまでの時間を返す。 */
private suspend fun micTest(context: Context, mic: MicSource, method: GlassesMicMethod, settings: Settings): String {
    val link = HeadsetLink(context)
    val cap = AudioCapture(context, link)
    try {
        val t0 = System.currentTimeMillis()
        if (!cap.start(mic, method, settings.glassesAddress)) return "マイクを開けませんでした"
        val openMs = System.currentTimeMillis() - t0
        if (mic == MicSource.GLASSES && !cap.usingGlassesMic) return "メガネのマイクを開けませんでした（この方法では使えないか、つながっていません）"
        var sum = 0.0
        var peak = 0f
        var n = 0
        withContext(Dispatchers.IO) {
            val frames = 3000 / 32
            repeat(frames) {
                val f = cap.read() ?: return@withContext
                for (x in f) { sum += x * x; if (kotlin.math.abs(x) > peak) peak = kotlin.math.abs(x) }
                n += f.size
            }
        }
        if (n == 0) return "音が届きませんでした"
        val rms = sqrt(sum / n)
        fun db(v: Double) = if (v <= 0) "-∞" else "%.1f".format(20 * log10(v))
        return "${cap.methodUsed}: 平均 ${db(rms)} dBFS、最大 ${db(peak.toDouble())} dBFS、開くまで ${openMs}ミリ秒" +
            (if (cap.scoOpenMs >= 0) "（経路 ${cap.scoOpenMs}ミリ秒）" else "") +
            "、エコーキャンセラー${if (cap.echoCancel) "あり" else "なし"}、欠け ${cap.lostMs}ミリ秒" +
            if (rms < 0.0005) "。ほぼ無音です" else ""
    } finally {
        cap.stop()
        link.release()
    }
}
