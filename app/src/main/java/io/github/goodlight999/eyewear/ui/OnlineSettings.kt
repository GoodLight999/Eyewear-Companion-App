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
    Note("キーがまだない欄は、キーを貼り付けると自動で保存します。保存済みのキーを入れ直すときは「貼り付けて保存」「保存」かキーボードの完了で置き換えます。保存したキーは画面に出さず、端末の鍵で暗号化して置きます。")
    SecretField(settings, ApiKeys.GEMINI_FREE, "Gemini の無料枠のキー（Google AI Studio で作れます）")
    SecretField(settings, ApiKeys.GEMINI_PAID, "Gemini の有料枠のキー（請求先を設定したプロジェクトのキー）")
    SecretField(settings, ApiKeys.OPENAI, "OpenAI のキー")
}

/**
 * API キーの入力欄。キーがまだないときは、キーの形のものを貼り付けたり打ったりして手を止めると自動で保存する（画面を離れても保存）。
 * 開いたときにあったキーと自分で保存したキーは、打ち間違いで消えないよう「貼り付けて保存」「保存」・キーボードの完了でだけ置き換える。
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
    /** 自動では置き換えない（開いたときにキーがあった・この画面で自分で保存した）。 */
    var replacing by remember { mutableStateOf(saved) }
    /** 最後に自分で保存しようとして、はねられた。 */
    var rejected by remember { mutableStateOf(false) }
    /**
     * 自動で保存するのはキーの形のもの（[validKey]）だけ。打っている途中の短い文字や、2回貼ってつながったキーは保存しない。
     * [explicit] は「保存」・完了キー・「貼り付けて保存」で保存したとき。キーの形でなければはねる（保存済みのキーは残る）。
     */
    fun save(value: String, explicit: Boolean = false) {
        if (value.isBlank()) return
        if (!explicit && (replacing || value == lastSaved)) return
        if (!validKey(value.trim())) {
            if (explicit) {
                rejected = true; noteIsError = true
                note = if (saved) "キーに見えないので保存しませんでした（前のキーはそのままです）" else "キーに見えないので保存しませんでした"
            }
            return
        }
        val r = settings.setApiKey(name, value)
        noteIsError = !r.saved
        rejected = explicit && !r.saved
        note = r.message ?: if (r.saved) "保存しました。アプリを閉じても残ります" else null
        if (r.saved) {
            saved = true; lastSaved = value
            if (explicit) replacing = true
        }
    }
    // 手を止めて0.8秒たったら保存する
    LaunchedEffect(text) {
        if (replacing || text.isBlank() || text == lastSaved) return@LaunchedEffect
        delay(AUTO_SAVE_MS)
        save(text)
    }
    // 保存する前に画面を離れても（下へ流す・アプリを閉じる）、入れたキーは保存する
    DisposableEffect(Unit) { onDispose { save(text) } }
    Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
    val typing = text.isNotBlank() && text != lastSaved
    val shownSaved = saved && !typing
    Text(
        when {
            typing && rejected -> "× いまの入力は保存していません（${if (saved) "前のキーが保存済み" else "キーはまだ入っていません"}）"
            typing && !validKey(text.trim()) && replacing -> "○ いまの入力はキーの形ではないので保存しません（前のキーは保存済み）"
            typing && replacing -> "○ 入れ直したキーは、まだ保存していません。「保存」を押してください（前のキーは保存済み）"
            typing && !validKey(text.trim()) -> "○ 入力中（キーの形になったら自動で保存します${if (saved) "。前のキーは保存済み" else ""}）"
            typing -> "○ 入力中（手を止めると保存します）"
            saved -> "● 保存済み"
            else -> "○ まだ入っていません"
        },
        fontSize = 13.sp, fontWeight = if (shownSaved) FontWeight.SemiBold else FontWeight.Normal,
        color = when {
            typing && rejected -> MaterialTheme.colorScheme.error
            shownSaved -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier.padding(bottom = 2.dp),
    )
    OutlinedTextField(
        value = text,
        // 長押しで貼ったときは、前の文字に足さず、貼ったものだけにする（キーが2つつながらないように）
        onValueChange = {
            val clip = if (text.isNotEmpty() && it.length - text.length >= MIN_KEY_LENGTH) clipboardText(context) else null
            text = pastedOver(text, it, clip); note = null; rejected = false
        },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { save(text, explicit = true) }),
        placeholder = { Text(if (replacing) "入れ直すときは、貼り付けて「保存」" else "貼り付けると自動で保存します") },
        modifier = Modifier.fillMaxWidth(),
    )
    Row {
        Button(onClick = {
            val p = clipboardText(context).orEmpty().trim()
            when {
                p.isEmpty() -> { noteIsError = true; note = "コピーした文字がありません" }
                // URL・メールアドレス・文章など、キーに見えないものは保存しない（保存済みのキーを消さないように）
                !validKey(p) -> {
                    noteIsError = true; note = "コピーした文字がキーに見えないので、保存しませんでした"
                }
                else -> { text = p; save(p, explicit = true) }
            }
        }) { Text("貼り付けて保存") }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(enabled = text.isNotBlank(), onClick = { save(text, explicit = true) }) { Text("保存") }
        if (saved) TextButton(onClick = {
            settings.setApiKey(name, null); saved = false; replacing = false; rejected = false
            text = ""; lastSaved = ""; noteIsError = false; note = "消しました"
        }) { Text("消す") }
    }
    note?.let {
        Text(it, fontSize = 12.sp, color = if (noteIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** キーを打つ手が止まってから保存するまでのミリ秒。 */
internal const val AUTO_SAVE_MS = 800L

/** 「貼り付けて保存」と、保存済みのキーの置き換えで受け付けるキーの最小の長さ（Gemini のキーは39字、OpenAI のキーはそれより長い）。 */
internal const val MIN_KEY_LENGTH = 20

/** URL・メールアドレス・文章・うっかり打った数文字など、キーに見えないものを見分ける。 */
internal fun looksLikeKey(s: String): Boolean =
    s.length >= MIN_KEY_LENGTH && "://" !in s && '@' !in s && s.none { it.isWhitespace() }

/** キーの形をしているか。[looksLikeKey] に加え、同じキーを2回貼ってつながったものをはねる。 */
internal fun validKey(s: String): Boolean {
    if (!looksLikeKey(s)) return false
    val half = s.length / 2
    if (s.length % 2 == 0 && s.substring(0, half) == s.substring(half)) return false
    // Gemini のキー（AIza で始まる39字）より長く、2つ目の AIza があれば、キーが2つつながっている
    if (s.startsWith("AIza") && s.length > GEMINI_KEY_LENGTH && s.indexOf("AIza", 1) >= 0) return false
    // 39字より長く、後ろの39字が Gemini のキーの形（別のキーの後ろに Gemini のキーがつながった）
    if (s.length > GEMINI_KEY_LENGTH && s.takeLast(GEMINI_KEY_LENGTH).startsWith("AIza")) return false
    // OpenAI のキーの頭が、先頭のほかにもある
    if (OPENAI_PREFIXES.any { s.indexOf(it, 1) >= 0 }) return false
    return true
}

private const val GEMINI_KEY_LENGTH = 39
private val OPENAI_PREFIXES = listOf("sk-proj-", "sk-svcacct-", "sk-admin-")

private fun clipboardText(context: android.content.Context): String? = runCatching {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
    clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
}.getOrNull()

private val KEY_PREFIXES = listOf("AIza", "sk-")

/**
 * 欄の文字が [old] から [new] に変わったとき、[MIN_KEY_LENGTH] 字以上がまとめて入った（貼り付けた）なら、前の文字に足さず、
 * 入ったキーだけを返す。入ったものは、まずクリップボードの中身 [clip] と照らし合わせ、合わなければ（キーボードの
 * クリップボード履歴から入れたなど）、差し込まれた位置を探して、キーの頭（AIza・sk-）で始まるものを取り出す。
 * 打っているとき、自動入力で欄ごと入れ替わったとき、キーの前半を打ってから後半を貼ったときは、そのまま [new]。
 */
internal fun pastedOver(old: String, new: String, clip: String?): String {
    if (old.isEmpty() || new.length - old.length < MIN_KEY_LENGTH) return new
    val wholeIsKey = validKey(new.filterNot { it.isWhitespace() })
    val c = clip?.trim().orEmpty()
    if (c.isNotEmpty() && c in new && validKey(c)) {
        // 前半を打ってから後半を貼った（欄全体がキーで、貼ったものがキーの頭で始まらない）
        if (wholeIsKey && KEY_PREFIXES.none { c.startsWith(it) }) return new
        return c
    }
    // クリップボードと合わない: old のどこかに n 字が差し込まれたとみて、その位置の候補からキーの頭で始まるものを探す
    val n = new.length - old.length
    var p = 0
    while (p < old.length && old[p] == new[p]) p++
    var q = 0
    while (q < old.length && old[old.length - 1 - q] == new[new.length - 1 - q]) q++
    for (at in maxOf(0, old.length - q)..p) {
        val x = new.substring(at, at + n).trim()
        if (KEY_PREFIXES.any { x.startsWith(it) } && validKey(x)) return x
    }
    return new
}
