package io.github.goodlight999.eyewear.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.goodlight999.eyewear.GlassesMicMethod
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.SppChannel
import io.github.goodlight999.eyewear.core.EyewearProfile
import io.github.goodlight999.eyewear.core.HostAction
import io.github.goodlight999.eyewear.core.Side
import io.github.goodlight999.eyewear.core.SwipeAction
import io.github.goodlight999.eyewear.core.TapAction
import io.github.goodlight999.eyewear.core.DevicePick
import io.github.goodlight999.eyewear.core.isEvian
import io.github.goodlight999.eyewear.glasses.GlassesController
import java.text.DateFormat
import java.util.Date

private class Change(val message: String, val apply: () -> Unit)

@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("MissingPermission")
@Composable
internal fun GlassesPanel(settings: Settings) {
    val context = LocalContext.current
    val app = context.applicationContext
    val st by GlassesController.state.collectAsState()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var expanded by rememberSaveable { mutableStateOf(true) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var change by remember { mutableStateOf<Change?>(null) }
    var address by remember { mutableStateOf(settings.glassesAddress) }
    var revision by remember { mutableStateOf(0) }
    var resumes by remember { mutableStateOf(0) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { revision++ }
    val audio = remember { app.getSystemService(AudioManager::class.java) }
    val activity = context as? androidx.activity.ComponentActivity
    DisposableEffect(activity) {
        val events = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { revision++ }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { revision++ }
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) { revision++; resumes++ }
        }
        activity?.lifecycle?.addObserver(observer)
        audio.registerAudioDeviceCallback(events, null)
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            audio.unregisterAudioDeviceCallback(events)
        }
    }
    val permitted = remember(revision) {
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }
    val devices = remember(revision, permitted) {
        if (!permitted) emptyList() else runCatching {
            app.getSystemService(BluetoothManager::class.java).adapter?.bondedDevices.orEmpty()
                .map { (it.name ?: "名称なし") to it.address }
                .sortedByDescending { it.first.contains("Eyewear", true) }
        }.getOrDefault(emptyList())
    }
    val a2dp = remember(revision) {
        runCatching {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }.map { it.address }.toSet()
        }.getOrDefault(emptySet())
    }
    val suggestion = if (address.isBlank()) DevicePick.suggestion(devices, a2dp)
        ?.let { picked -> devices.find { it.second == picked } } else null
    val target = if (address.isBlank()) DevicePick.automatic(devices)
        ?.let { picked -> devices.find { it.second == picked } }
        else devices.find { it.second.equals(address, true) }
    val connected = target != null && a2dp.any { it.equals(target.second, true) }
    val fresh = st.address == target?.second && st.readAt > 0L
    val canWrite = fresh && !st.busy && !st.failed &&
        (isEvian(st.modelId) || (address.isNotBlank() && st.modelId == null && st.version != null))
    LaunchedEffect(target) { change = null }
    // 自動の読み取りは画面を開いたときだけ。接続が変わったときは表示を直すだけで、メガネとの制御接続は開かない（省電力）。
    LaunchedEffect(resumes) {
        if (resumes > 0 && connected && !st.busy && (!fresh || System.currentTimeMillis() - st.readAt > 120_000L)) {
            GlassesController.readAll(app)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        EyewearDrawing()
        val deviceAction: @Composable () -> Unit = {
            when {
                !permitted -> Button(onClick = { permission.launch(Manifest.permission.BLUETOOTH_CONNECT) }) { Text("許可") }
                suggestion != null -> TextButton(enabled = !st.busy, onClick = {
                    GlassesController.select(app, suggestion.second)
                    address = suggestion.second
                    GlassesController.readAll(app)
                }) { Text("メガネに指定") }
                target == null -> TextButton(onClick = { expanded = true }) { Text("機器を選択") }
                else -> OutlinedButton(enabled = !st.busy, onClick = { GlassesController.readAll(app) }) {
                    Text(if (st.busy) "通信中" else "更新")
                }
            }
        }
        val title: @Composable () -> Unit = {
            Text("HUAWEI Eyewear", style = MaterialTheme.typography.titleLarge)
        }
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            if (maxWidth >= ((if (suggestion != null || target == null) 360 else 300) * fontScale).dp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) { title() }
                    deviceAction()
                }
            } else {
                Column(Modifier.fillMaxWidth()) {
                    title()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { deviceAction() }
                }
            }
        }
        Text("HW2002-2S C1  ·  ブラック", style = MaterialTheme.typography.titleMedium)
        Text(when {
            !permitted -> "近くのデバイスへのアクセスが必要です"
            suggestion != null -> "接続中の機器  ${suggestion.first}"
            target == null -> "Bluetooth でペアリングし、機器を選択してください"
            connected -> "${target.first}  ·  音楽用の接続あり"
            else -> "${target.first}  ·  音楽用の接続なし"
        }, color = muted, fontSize = 13.sp)
        val b = st.battery.takeIf { fresh }
        if (b?.left != null || b?.right != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Battery("左", b?.left, b?.charging?.getOrNull(0) == true, Modifier.weight(1f))
                Battery("右", b?.right, b?.charging?.getOrNull(1) == true, Modifier.weight(1f))
            }
        } else if (b?.global != null) Battery("電池", b.global, b.charging.any { it }, Modifier.fillMaxWidth())
        if (st.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (fresh && b != null) Text("最終取得  " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(st.readAt)),
            color = muted, fontSize = 12.sp)
        if (st.lastResult.isNotBlank() && (expanded || st.busy || st.failed ||
            !fresh || b == null)) Text(st.lastResult, fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "管理を閉じる" else "メガネを管理") }
            TextButton(onClick = { context.startActivity(Intent(SystemSettings.ACTION_BLUETOOTH_SETTINGS)) }) { Text("Bluetooth 設定") }
        }
        if (!expanded) return@Column
        if (permitted && !st.busy) {
            key(address, devices) {
                Choice("接続先", listOf("自動判定" to "") + devices.map {
                    "${it.first} · ${it.second.takeLast(5)}" to it.second
                }, address) {
                    GlassesController.select(app, it)
                    address = it
                    change = null
                    if (it.isNotBlank()) GlassesController.readAll(app)
                }
            }
        }
        if ((!fresh || st.failed || b == null) && !st.busy && target != null) {
            Text("「更新」で電池と設定を取得します。接続できない場合は Audio Connect や AI Life を閉じてからお試しください。",
                color = muted, fontSize = 13.sp)
        }
        if (fresh) {
            if (!isEvian(st.modelId)) Text(when {
                st.modelId != null -> "想定と異なる機器 ID です。読み取りのみ利用できます。"
                st.version == null -> "機器情報を取得できません。接続後に更新してください。"
                address.isBlank() -> "機器 ID が不明です。変更するには接続先を明示的に選んでください。"
                else -> "機器 ID が不明です。選択した機器が初代かご確認ください。"
            }, color = MaterialTheme.colorScheme.error)
            Section("接続と通話")
            val yesNo = listOf("オン" to true, "オフ" to false)
            Setting("2台同時接続", st.multi, yesNo, canWrite, { change = it }) { GlassesController.setMulti(app, it) }
            for (host in st.hosts) {
                val status = when (host.status) { 9 -> "再生中"; null -> "登録済み"; 0 -> "未接続"; else -> "接続中" }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(host.label)
                        Text(listOfNotNull(status, if (host.preferred == true) "優先" else null,
                            host.automatic?.let { if (it) "自動接続オン" else "自動接続オフ" }).joinToString(" · "),
                            color = muted, fontSize = 12.sp)
                    }
                    val actions = HostAction.entries.filter { host.applied(it) == false }
                    if (isEvian(st.modelId) && actions.isNotEmpty()) key(host) {
                        var open by remember { mutableStateOf(false) }
                        Column {
                            TextButton(enabled = canWrite, onClick = { open = true }) { Text("操作") }
                            androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                                for (action in actions) {
                                    androidx.compose.material3.DropdownMenuItem(text = { Text(action.label) }, onClick = {
                                        open = false
                                        change = Change("${host.label}\n${action.label}") {
                                            GlassesController.changeHost(app, host, action)
                                        }
                                    })
                                }
                            }
                        }
                    }
                }
            }
            if (st.pairing == true) Text("ペアリング待機中です。新しい端末から接続してください。")
            if (st.pairing == false && isEvian(st.modelId)) {
                OutlinedButton(enabled = canWrite, onClick = {
                    change = Change("新しい端末とペアリングできる状態にします。") { GlassesController.pair(app) }
                }) { Text("新しい端末を追加") }
            }
            Setting("騒がしいときに音量を上げる", st.volume, yesNo, canWrite, { change = it }) { GlassesController.setVolume(app, it) }
            if (st.volume != null) Text("音楽などの再生中、音量が13〜15段のときだけ効きます。通話には効きません。",
                color = muted, fontSize = 12.sp)
            Setting("ダブルタップで応答", st.answer, yesNo, canWrite, { change = it }) { GlassesController.setCallDoubleTap(app, it) }
            Setting("長押しで着信拒否", st.reject, yesNo, canWrite, { change = it }) { GlassesController.setHoldReject(app, it) }
            Section("タッチ操作")
            for (side in Side.entries) {
                Setting("${side.label}のダブルタップ", st.doubleTap[side], TapAction.entries.map { it.label to it },
                    canWrite, { change = it }) { GlassesController.setDoubleTap(app, side, it) }
                Setting("${side.label}のスワイプ", st.swipe[side], SwipeAction.entries.map { it.label to it },
                    canWrite, { change = it }) { GlassesController.setSwipe(app, side, it) }
            }
            Setting("装着検出", st.wear, yesNo, canWrite, { change = it }) { GlassesController.setWear(app, it) }
            Setting("装着したときの挨拶", st.greeting, yesNo, canWrite, { change = it }) { GlassesController.setGreeting(app, it) }
            Text("機器 ID  ${st.modelId ?: "不明"}    ソフトウェア  ${st.version ?: "不明"}", fontSize = 12.sp, color = muted)
        }
        HorizontalDivider()
        TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "詳細を閉じる" else "通信設定と診断") }
        if (advanced && !st.busy) {
            Choice("マイク", GlassesMicMethod.entries.map { it.label to it }, settings.glassesMicMethod) { settings.glassesMicMethod = it }
            Choice("通信方式", EyewearProfile.entries.map { it.label to it }, settings.glassesProfile) {
                settings.glassesProfile = it
                GlassesController.select(app, address)
            }
            Choice("接続経路", SppChannel.entries.map { it.label to it }, settings.sppChannel) { settings.sppChannel = it }
            NumberField("応答待ち（ミリ秒）", settings.glassesReplyMs) { settings.glassesReplyMs = it.coerceIn(200, 5000) }
            TextButton(onClick = { context.startActivity(Intent(context, DiagnosticsActivity::class.java)) }) { Text("診断を開く") }
        }
    }
    change?.let { action ->
        AlertDialog(onDismissRequest = { change = null },
            title = { Text("メガネの設定を変更") },
            text = { Text("${target?.first}  ·  ${target?.second?.takeLast(5)}\n\n${action.message}") },
            confirmButton = { Button(enabled = canWrite, onClick = { change = null; action.apply() }) { Text("適用") } },
            dismissButton = { TextButton(onClick = { change = null }) { Text("キャンセル") } })
    }
}

@Composable
private fun Battery(label: String, level: Int?, charging: Boolean, modifier: Modifier) {
    Column(modifier) {
        Text("$label  " + (level?.let { "$it%" } ?: "不明") + if (charging) "  充電中" else "",
            style = MaterialTheme.typography.titleMedium)
        if (level != null) LinearProgressIndicator(progress = { level / 100f }, modifier = Modifier.fillMaxWidth(),
            color = if (level <= 15) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun <T : Any> Setting(label: String, current: T?, options: List<Pair<String, T>>, enabled: Boolean,
    confirm: (Change) -> Unit, applyValue: (T) -> Unit) {
    val name = options.find { it.second == current }?.first
    if (current == null || !enabled) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(label, Modifier.weight(1f))
            Text(name ?: "未取得", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false),
                textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
        return
    }
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.End) {
            TextButton(onClick = { open = true }) { Text("$name  ▾", textAlign = androidx.compose.ui.text.style.TextAlign.End) }
            androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for ((title, value) in options) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text(title) }, enabled = value != current, onClick = {
                        open = false
                        confirm(Change("$label\n$name  →  $title") { applyValue(value) })
                    })
                }
            }
        }
    }
}
