package io.github.goodlight999.eyewear.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.goodlight999.eyewear.ApiKeys
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.TranslateEngine
import io.github.goodlight999.eyewear.core.online.OnlineProvider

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
        SecretField(settings, ApiKeys.GEMINI_FREE, "Gemini の無料枠のキー（Google AI Studio で作れます）")
    } else {
        Choice("有料枠で使う API", OnlineProvider.entries.map { it.label to it }, provider) {
            provider = it; settings.paidProvider = it
        }
        Note("有料枠では、送った音が製品の改善に使われることはありません。料金は各社の管理画面が正本で、ここに出すのは料金表からの目安です。")
        if (provider == OnlineProvider.GEMINI) {
            Note("Gemini: 送った音1分あたり約$0.0053、訳の声1分あたり約$0.0315（両方で1分あたり約$0.037）。")
            SecretField(settings, ApiKeys.GEMINI_PAID, "Gemini の有料枠のキー（請求先を設定したプロジェクトのキー）")
        } else {
            Note("OpenAI: 送った音1分あたり$0.034。訳す先の言語の声には黙ります。声の種類は選べず、話している人の声に似せます。")
            SecretField(settings, ApiKeys.OPENAI, "OpenAI のキー")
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
    val d = settings.onlineToday()
    Note(
        "今日送った音: %.1f分、受け取った訳の声: %.1f分".format(d.inputSec / 60, d.outputSec / 60) +
            if (d.costUsd > 0) "（有料枠の目安 $%.3f）".format(d.costUsd) else "",
    )
}

/** API キーの入力欄。保存した値は表示せず、保存済みかどうかだけを出す。 */
@Composable
internal fun SecretField(settings: Settings, name: String, label: String) {
    var saved by remember { mutableStateOf(settings.hasApiKey(name)) }
    var text by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<Settings.KeySave?>(null) }
    Text(
        label + if (saved) "（保存済み）" else "（まだ入っていません）",
        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
    )
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        placeholder = { Text(if (saved) "入れ直すときだけ貼り付け" else "ここに貼り付け") },
        modifier = Modifier.fillMaxWidth(),
    )
    Row {
        TextButton(enabled = text.isNotBlank(), onClick = {
            val r = settings.setApiKey(name, text)
            note = r
            if (r.saved) {
                text = ""
                saved = true
            }
        }) { Text("保存") }
        if (saved) TextButton(onClick = { settings.setApiKey(name, null); saved = false; note = null }) { Text("消す") }
    }
    note?.message?.let {
        Text(it, fontSize = 12.sp, color = if (note?.saved == true) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
    }
}
