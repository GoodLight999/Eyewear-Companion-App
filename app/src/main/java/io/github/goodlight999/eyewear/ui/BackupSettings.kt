package io.github.goodlight999.eyewear.ui

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.core.SettingsBackup
import java.time.LocalDate

/**
 * 設定をファイルに書き出し、読み込む（入れ直しや機種変更のとき用）。
 * アプリのバックアップは切ってあるので（キーを端末の外に出さないため）、入れ直すと設定は消える。その代わり。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BackupSettings(settings: Settings) {
    val context = LocalContext.current
    var includeKeys by rememberSaveable { mutableStateOf(false) }
    // 読み込んだあと描き直した画面では、読み込みの結果を出す
    var note by remember { mutableStateOf(settings.takeImportNote()?.let { it to false }) }
    val writer = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        note = runCatching {
            val text = settings.exportBackup(includeKeys)
            context.contentResolver.openOutputStream(uri, "w")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        }.fold(
            { (if (includeKeys) "書き出しました（API キーも入っています。人に渡さないでください）" else "書き出しました（API キーは入っていません）") to false },
            { "書き出せませんでした" to true },
        )
    }
    val reader = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val result = runCatching {
            val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            settings.importBackup(text)
        }
        result.onSuccess { r ->
            io.github.goodlight999.eyewear.service.CompanionService.applyAgentPreference(context)
            val keys = when {
                r.keysSaved == 0 && r.keysFailed == 0 -> ""
                r.keysFailed == 0 -> "、API キー${r.keysSaved}件"
                else -> "、API キー${r.keysSaved}件（${r.keysFailed}件は保存できませんでした）"
            }
            val skipped = if (r.skipped > 0) "。読めない項目が${r.skipped}件あったので飛ばしました" else ""
            settings.lastImportNote = "設定${r.settings}件${keys}を読み込みました$skipped"
            // 画面の表示を読み込んだ設定で描き直す
            (context as? Activity)?.recreate()
        }.onFailure { e ->
            note = ((e as? SettingsBackup.BadFile)?.message ?: "読み込めませんでした") to true
        }
    }
    Text(
        "入れ直しや機種変更のときに、設定をファイルで持ち運べます。読み込むと、ファイルにある設定で上書きします。",
        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Toggle("API キーも書き出す（ファイルにキーがそのまま入ります。持っている人は誰でもキーを使えます）", includeKeys) { includeKeys = it }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { writer.launch("eyewear-settings-${LocalDate.now()}.json") }) { Text("設定を書き出す") }
        OutlinedButton(onClick = { reader.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text("設定を読み込む") }
    }
    note?.let { (text, error) ->
        Text(
            text, fontSize = 12.sp,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
