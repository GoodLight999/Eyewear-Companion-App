package io.github.goodlight999.eyewear.ui

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.goodlight999.eyewear.ApiKeys
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.TranslateEngine
import io.github.goodlight999.eyewear.core.online.OnlineProvider
import kotlinx.coroutines.delay

@Composable
private fun Note(text: String) {
    Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 2.dp))
}

/**
 * 翻訳をどこでするか（端末・オンラインの無料枠・有料枠）と、オンラインの設定。
 * API キーは画面に出さず、保存済みかどうかだけを見せる。
 */
@Composable
internal fun OnlineTranslateSettings(settings: Settings) {
    var engine by remember { mutableStateOf(settings.translateEngine) }
    Choice("翻訳のしかた", TranslateEngine.entries.map { it.label to it }, engine) {
        engine = it; settings.translateEngine = it
    }
    if (engine == TranslateEngine.DEVICE) {
        Note("端末に保存したモデルだけで訳します。電波がなくても使え、音は端末の外に出ません。")
        Note("オンラインで訳すときは、上の「翻訳のしかた」を押して選びます。キーは先に入れておけます。")
        ApiKeyFields(settings)
        return
    }
    var provider by remember { mutableStateOf(settings.paidProvider) }
    if (engine == TranslateEngine.ONLINE_FREE) {
        Note(
            "Gemini Live Translate の無料枠で訳します。料金はかかりませんが、送った音と訳は Google の製品の改善に使われます（Gemini API の利用規約）。" +
                "請求先アカウントを設定していないプロジェクトのキーを入れてください。請求先を設定したプロジェクトのキーだと、有料枠として料金がかかります。",
        )
        Note(
            "無料枠の上限は1分あたり2万トークン（音1秒が25トークン）です。送った音を数え、上限の8割で知らせ、95%で送るのをしばらく止めます。" +
                "ただ、一人の話し声では1分あたり多くても1,500トークン（上限の約7.5%）なので、ふつうはここまで届きません。" +
                "Google から上限に達したと返されたときは、その場でオンラインを止めます（設定により端末の翻訳に切り替え）。",
        )
    } else {
        Choice("有料枠で使う API", OnlineProvider.entries.map { it.label to it }, provider) {
            provider = it; settings.paidProvider = it
        }
        Note("有料枠では、送った音が製品の改善に使われることはありません。料金は各社の管理画面が正本で、ここに出すのは料金表からの目安です。")
        if (provider == OnlineProvider.GEMINI) {
            Note("Gemini: 送った音1分あたり約$0.0053、訳の声1分あたり約$0.0315（両方で1分あたり約$0.037）。")
        } else {
            Note("OpenAI: 送った音1分あたり$0.034。訳す先の言語の声には黙ります。声の種類は選べず、話している人の声に似せます。")
            Toggle("原文の文字も受け取る（書き起こしに1分あたり$0.017が別にかかる）", settings.openAiSourceTranscript) {
                settings.openAiSourceTranscript = it
            }
        }
    }
    Note(
        "相手の言葉は自動で見分けます（「相手の言葉」の設定は使いません）。話し声があるあいだと、その前後の少しだけ音を送り、" +
            "黙っているあいだは送りません。1分黙ると接続を閉じ、次に話し始めたときに繋ぎ直します。",
    )
    Note("訳の声は、話している人の声に似せます。Gemini では「読み上げる声」を「いつも女性の声」「いつも男性の声」にすると、用意された声で読みます。")
    Toggle("オンラインが使えないときは端末の翻訳に切り替える（キーが違う・上限・繋がらないとき）", settings.onlineFallback) {
        settings.onlineFallback = it
    }
    ApiKeyFields(settings)
    val d = settings.onlineToday()
    Note(
        "今日送った音: %.1f分、受け取った訳の声: %.1f分".format(d.inputSec / 60, d.outputSec / 60) +
            if (d.costUsd > 0) "（有料枠の目安 $%.3f）".format(d.costUsd) else "",
    )
}

/** API キーの欄（どの翻訳のしかたを選んでいても出す。オンラインに切り替える前に入れておけるように）。 */
@Composable
private fun ApiKeyFields(settings: Settings) {
    Text(
        "API キー（オンライン翻訳用）",
        fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 10.dp),
    )
    Note("貼り付けると自動で保存します。保存したキーは画面に出さず、端末の鍵で暗号化して置きます。")
    SecretField(settings, ApiKeys.GEMINI_FREE, "Gemini の無料枠のキー（Google AI Studio で作れます）")
    SecretField(settings, ApiKeys.GEMINI_PAID, "Gemini の有料枠のキー（請求先を設定したプロジェクトのキー）")
    SecretField(settings, ApiKeys.OPENAI, "OpenAI のキー")
}

/**
 * API キーの入力欄。貼り付けたり打ったりして手を止めると自動で保存する（「保存」を押しても、キーボードの完了でも、画面を離れても保存）。
 * 保存した値は画面に出さず、保存済みかどうかだけを出す。
 */
@Composable
internal fun SecretField(settings: Settings, name: String, label: String) {
    val context = LocalContext.current
    var saved by remember { mutableStateOf(settings.hasApiKey(name)) }
    var text by remember { mutableStateOf("") }
    /** 最後に保存した入力（同じものを何度も保存しない）。 */
    var lastSaved by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var noteIsError by remember { mutableStateOf(false) }
    /** 開いたときにキーがすでにあった（あるキーは、自動では置き換えない。「保存」か完了キーで置き換える）。 */
    var replacing by remember { mutableStateOf(saved) }
    fun save(value: String) {
        if (value.isBlank() || value == lastSaved) return
        val r = settings.setApiKey(name, value)
        noteIsError = !r.saved
        note = r.message ?: if (r.saved) "保存しました。アプリを閉じても残ります" else null
        if (r.saved) {
            saved = true; lastSaved = value
            // キーらしい長さのものを保存したら、そのあとの打ち間違いでは置き換えない（置き換えは「保存」か完了キーで）
            if (value.length >= MIN_KEY_LENGTH) replacing = true
        }
    }
    // 手を止めて0.8秒たったら保存する
    LaunchedEffect(text) {
        if (replacing || text.isBlank() || text == lastSaved) return@LaunchedEffect
        delay(AUTO_SAVE_MS)
        save(text)
    }
    // 保存する前に画面を離れても（下へ流す・アプリを閉じる）、入れたキーは保存する
    DisposableEffect(Unit) { onDispose { if (!replacing) save(text) } }
    Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
    val typing = text.isNotBlank() && text != lastSaved
    Text(
        when {
            typing && replacing -> "● 保存済み（入れ直したキーは、まだ保存していません。「保存」を押してください）"
            typing -> "○ 入力中（手を止めると保存します）"
            saved -> "● 保存済み"
            else -> "○ まだ入っていません"
        },
        fontSize = 13.sp, fontWeight = if (saved) FontWeight.SemiBold else FontWeight.Normal,
        color = if (saved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 2.dp),
    )
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; note = null },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { save(text) }),
        placeholder = { Text(if (replacing) "入れ直すときは、貼り付けて「保存」" else "貼り付けると自動で保存します") },
        modifier = Modifier.fillMaxWidth(),
    )
    Row {
        Button(onClick = {
            val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
            val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            val p = pasted.trim()
            when {
                p.isEmpty() -> { noteIsError = true; note = "コピーした文字がありません" }
                // URL・メールアドレス・文章など、キーに見えないものは保存しない（保存済みのキーを消さないように）
                p.length < MIN_KEY_LENGTH || "://" in p || '@' in p || p.any { it.isWhitespace() } -> {
                    noteIsError = true; note = "コピーした文字がキーに見えないので、保存しませんでした"
                }
                else -> { text = p; lastSaved = ""; save(p) }
            }
        }) { Text("貼り付けて保存") }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(enabled = text.isNotBlank(), onClick = { lastSaved = ""; save(text) }) { Text("保存") }
        if (saved) TextButton(onClick = {
            settings.setApiKey(name, null); saved = false; replacing = false; text = ""; lastSaved = ""; noteIsError = false; note = "消しました"
        }) { Text("消す") }
    }
    note?.let {
        Text(it, fontSize = 12.sp, color = if (noteIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** キーを打つ手が止まってから保存するまでのミリ秒。 */
internal const val AUTO_SAVE_MS = 800L

/** 「貼り付けて保存」で受け付けるキーの最小の長さ（Gemini のキーは39字、OpenAI のキーはそれより長い）。 */
internal const val MIN_KEY_LENGTH = 20
