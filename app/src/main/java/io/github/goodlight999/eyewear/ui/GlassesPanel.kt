package io.github.goodlight999.eyewear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.goodlight999.eyewear.GlassesMicMethod
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.SppChannel
import io.github.goodlight999.eyewear.core.EyewearCommands
import io.github.goodlight999.eyewear.core.EyewearProfile
import io.github.goodlight999.eyewear.core.Side
import io.github.goodlight999.eyewear.core.SwipeAction
import io.github.goodlight999.eyewear.core.TapAction
import io.github.goodlight999.eyewear.glasses.GlassesController

/**
 * メガネの電池・型番・タッチ操作の割り当て。読み書きは公開解析に基づき、初代での動作は未確認。
 * 書き込みは「書く」を押したときだけ。
 */
@Composable
internal fun GlassesPanel(settings: Settings) {
    val context = LocalContext.current
    val st by GlassesController.state.collectAsState()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "電池やタッチ操作の割り当ては、Huawei 独自の制御経路で読み書きします。初代でまだ確かめていません。" +
                "AI Life や Audio Connect がメガネとつながっていると読めないことがあるので、そのときは公式アプリを閉じてください。",
            fontSize = 12.sp, color = muted,
        )
        Choice("メガネのマイクの開き方", GlassesMicMethod.entries.map { it.label to it }, settings.glassesMicMethod) {
            settings.glassesMicMethod = it
        }
        Choice("話し方の型", EyewearProfile.entries.map { it.label to it }, settings.glassesProfile) { settings.glassesProfile = it }
        Choice("つなぐ経路", SppChannel.entries.map { it.label to it }, settings.sppChannel) { settings.sppChannel = it }
        TextArea("メガネの Bluetooth アドレス（空なら名前に Eyewear を含む機器）", settings.glassesAddress) {
            settings.glassesAddress = it.trim()
        }
        NumberField("返事を待つミリ秒", settings.glassesReplyMs) { settings.glassesReplyMs = it.coerceIn(200, 5000) }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(enabled = !st.busy, onClick = { GlassesController.readAll(context) }) { Text("メガネから読む") }
        }
        if (st.lastResult.isNotBlank()) Text(st.lastResult, fontSize = 13.sp)

        val b = st.battery
        Text(
            buildString {
                append("電池: ")
                append(
                    when {
                        b == null -> "未取得"
                        else -> listOfNotNull(
                            b.left?.let { "左 $it%" }, b.right?.let { "右 $it%" },
                            b.global?.let { "全体 $it%" }, b.case?.let { "充電ケーブル側 $it%" },
                        ).joinToString("、").ifBlank { "値なし" } + if (b.charging.any { it }) "（充電中）" else ""
                    }
                )
                append("\n型番の識別: ${st.modelId ?: "未取得"}")
                st.modelId?.let { if (it == EyewearCommands.FIRST_GEN_MODEL_ID) append("（初代と同じ ID）") else append("（初代の 000139 とは違います）") }
                append("\nソフトウェア: ${st.version ?: "未取得"}")
                if (st.channelUsed.isNotBlank()) append("\n経路: ${st.channelUsed}")
            },
            fontSize = 13.sp,
        )

        for (side in Side.entries) {
            WriteChoice(
                "${side.label}のダブルタップ（今: ${st.doubleTap[side]?.label ?: "未取得"}）",
                TapAction.entries.map { it.label to it }, TapAction.ASSISTANT, !st.busy,
            ) { GlassesController.setDoubleTap(context, side, it) }
        }
        for (side in Side.entries) {
            WriteChoice(
                "${side.label}のスワイプ（今: ${st.swipe[side]?.label ?: "未取得"}）",
                SwipeAction.entries.map { it.label to it }, SwipeAction.VOLUME, !st.busy,
            ) { GlassesController.setSwipe(context, side, it) }
        }
        WriteChoice(
            "装着検出（今: ${st.wear?.let { if (it) "オン" else "オフ" } ?: "未取得"}）",
            listOf("オン" to true, "オフ" to false), true, !st.busy,
        ) { GlassesController.setWear(context, it) }
        WriteChoice("通話中のダブルタップ", listOf("応答する" to true, "なし" to false), true, !st.busy) {
            GlassesController.setCallDoubleTap(context, it)
        }
        WriteChoice("長押しで着信を拒否", listOf("オン" to true, "オフ" to false), true, !st.busy) {
            GlassesController.setHoldReject(context, it)
        }
    }
}

/** 選んでから「書く」を押したときだけメガネに書き込む。 */
@Composable
private fun <T> WriteChoice(label: String, options: List<Pair<String, T>>, initial: T, enabled: Boolean, onWrite: (T) -> Unit) {
    var picked by remember { mutableStateOf(initial) }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Column(Modifier.weight(1f)) {
            Choice(label, options, initial) { picked = it }
        }
        TextButton(enabled = enabled, onClick = { onWrite(picked) }) { Text("書く") }
    }
}
