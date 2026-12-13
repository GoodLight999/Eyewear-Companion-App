package io.github.goodlight999.eyewear.glasses

import android.content.Context
import io.github.goodlight999.eyewear.AppState
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.core.EyewearCommands
import io.github.goodlight999.eyewear.core.EyewearProfile
import io.github.goodlight999.eyewear.core.Mbb
import io.github.goodlight999.eyewear.core.MbbBattery
import io.github.goodlight999.eyewear.core.MbbPacket
import io.github.goodlight999.eyewear.core.Side
import io.github.goodlight999.eyewear.core.SwipeAction
import io.github.goodlight999.eyewear.core.TapAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 画面に出すメガネの状態。読めなかった項目は null。 */
data class GlassesState(
    val busy: Boolean = false,
    val lastResult: String = "",
    val channelUsed: String = "",
    val battery: MbbBattery? = null,
    val modelId: String? = null,
    val version: String? = null,
    val doubleTap: Map<Side, TapAction?> = emptyMap(),
    val swipe: Map<Side, SwipeAction?> = emptyMap(),
    val wear: Boolean? = null,
    val raw: List<String> = emptyList(),
)

/**
 * メガネの読み書き。書き込みは押されたときだけ行い、すぐ読み直して変わったかを確かめる。
 */
object GlassesController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private val _state = MutableStateFlow(GlassesState())
    val state: StateFlow<GlassesState> = _state

    private fun log(line: String) {
        _state.update { it.copy(raw = (it.raw + line).takeLast(200)) }
    }

    fun clearRaw() = _state.update { it.copy(raw = emptyList()) }

    private fun run(context: Context, title: String, block: suspend GlassesLink.Session.(EyewearProfile) -> String) {
        val settings = Settings(context)
        scope.launch {
            lock.withLock {
                // 前回の値で今回の書き込みを「反映済み」と判定しない。
                _state.update { GlassesState(busy = true, lastResult = "$title…", raw = it.raw) }
                val link = GlassesLink(context)
                val r = link.session(settings.glassesAddress, settings.sppChannel, settings.glassesReplyMs.toLong(), ::log) {
                    _state.update { it.copy(channelUsed = channelUsed) }
                    block(settings.glassesProfile)
                }
                val msg = r.getOrElse { "失敗: ${it.message}" }
                _state.update { it.copy(busy = false, lastResult = "$title: $msg") }
                AppState.add("メガネ", "$title: $msg")
            }
        }
    }

    private suspend fun GlassesLink.Session.readInto(profile: EyewearProfile): List<String> {
        val got = ArrayList<String>()
        reply(request(EyewearCommands.batteryRead()), Mbb.BATTERY)?.let { p ->
            MbbBattery.of(p)?.let { b -> _state.update { it.copy(battery = b) }; got += "電池" }
        }
        reply(request(EyewearCommands.versionRead()), Mbb.VERSION)?.let { p ->
            _state.update { it.copy(modelId = EyewearCommands.modelId(p), version = EyewearCommands.softwareVersion(p)) }
            got += "型番"
        }
        reply(request(EyewearCommands.doubleTapRead(profile)), Mbb.DOUBLE_TAP_READ)?.let { p ->
            _state.update { it.copy(doubleTap = readSides(p, profile) { v -> TapAction.of(v) }) }
            got += "ダブルタップ"
        }
        reply(request(EyewearCommands.swipeRead()), Mbb.SWIPE_READ)?.let { p ->
            _state.update { it.copy(swipe = mapOf(Side.LEFT to SwipeAction.of(p.scalar(1)), Side.RIGHT to SwipeAction.of(p.scalar(2)))) }
            got += "スワイプ"
        }
        reply(request(EyewearCommands.wearRead()), Mbb.WEAR_READ)?.let { p ->
            p.scalar(1)?.let { v -> _state.update { it.copy(wear = v == 1) }; got += "装着検出" }
        }
        return got
    }

    /**
     * 返事は左右がタグ1と2（PairFree の解析では、Gentle Monster 型は問い合わせだけタグ3で、
     * 値は同じくタグ1と2で読む）。タグ1と2がなくタグ3に2バイトある返事が来たときだけ、それを左右とみなす（推測）。
     */
    private fun <T> readSides(p: MbbPacket, @Suppress("UNUSED_PARAMETER") profile: EyewearProfile, conv: (Int?) -> T?): Map<Side, T?> {
        val l = p.scalar(1)
        val r = p.scalar(2)
        if (l != null || r != null) return mapOf(Side.LEFT to conv(l), Side.RIGHT to conv(r))
        val v = p.field(3)
        return mapOf(
            Side.LEFT to conv(v?.getOrNull(0)?.toInt()?.and(0xff)),
            Side.RIGHT to conv(v?.getOrNull(1)?.toInt()?.and(0xff)),
        )
    }

    fun readAll(context: Context) = run(context, "読み取り") { profile ->
        val got = readInto(profile)
        if (got.isEmpty()) "返事がありませんでした。型の選択か、つなぐ経路を変えて試してください" else "${got.joinToString("・")}を読めました"
    }

    /** 書き込んでから読み直し、変わったかで結果を決める。 */
    private fun write(context: Context, title: String, packet: MbbPacket, check: (GlassesState) -> Boolean?) =
        run(context, title) { profile ->
            val replies = request(packet)
            val acked = replies.any { it.service == packet.service && it.command == packet.command }
            readInto(profile)
            when (check(_state.value)) {
                true -> "反映されました"
                false -> if (acked) "メガネは受け取りましたが、読み直すと変わっていません" else "反映されませんでした"
                null -> if (acked) "メガネは受け取りました（読み直しでは確かめられません）" else "返事がありませんでした"
            }
        }

    fun setDoubleTap(context: Context, side: Side, action: TapAction) =
        write(context, "${side.label}のダブルタップを「${action.label}」に", EyewearCommands.doubleTapWrite(side, action)) {
            it.doubleTap[side]?.let { v -> v == action }
        }

    fun setSwipe(context: Context, side: Side, action: SwipeAction) =
        write(context, "${side.label}のスワイプを「${action.label}」に", EyewearCommands.swipeWrite(side, action)) {
            it.swipe[side]?.let { v -> v == action }
        }

    fun setWear(context: Context, on: Boolean) =
        write(context, "装着検出を${if (on) "オン" else "オフ"}に", EyewearCommands.wearWrite(on)) {
            it.wear?.let { v -> v == on }
        }

    fun setCallDoubleTap(context: Context, answer: Boolean) =
        write(context, "通話中のダブルタップを${if (answer) "応答" else "なし"}に", EyewearCommands.callDoubleTapWrite(answer)) { null }

    fun setHoldReject(context: Context, on: Boolean) =
        write(context, "長押しで着信拒否を${if (on) "オン" else "オフ"}に", EyewearCommands.holdRejectWrite(on)) { null }
}
