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
import io.github.goodlight999.eyewear.core.PairedHost
import io.github.goodlight999.eyewear.core.HostAction
import io.github.goodlight999.eyewear.core.isEvian
import io.github.goodlight999.eyewear.core.switchValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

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
    val address: String = "",
    val failed: Boolean = false,
    val readAt: Long = 0L,
    val answer: Boolean? = null,
    val reject: Boolean? = null,
    val multi: Boolean? = null,
    /** 騒がしいときに音量を上げる（2B 88）。この機種で効くのは再生中、音量が13〜15段のときだけ */
    val volume: Boolean? = null,
    /** 装着したときの挨拶（2B 0F） */
    val greeting: Boolean? = null,
    val pairing: Boolean? = null,
    val hosts: List<PairedHost> = emptyList(),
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

    fun select(context: Context, address: String) {
        if (_state.value.busy) return
        Settings(context).glassesAddress = address
        _state.value = GlassesState()
    }

    private fun run(
        context: Context, title: String, detail: Boolean = false,
        block: suspend GlassesLink.Session.(EyewearProfile) -> String,
    ) {
        if (!lock.tryLock()) return
        val app = context.applicationContext
        val settings = Settings(app)
        val target = settings.glassesAddress
        val profile = settings.glassesProfile
        _state.update { it.copy(busy = true, lastResult = "$title…") }
        scope.launch {
            try {
                val r = GlassesLink(app).session(target, settings.sppChannel, settings.glassesReplyMs.toLong(), ::log, detail) {
                    _state.update {
                        if (it.address == address) it.copy(channelUsed = channelUsed)
                        else GlassesState(busy = true, address = address, channelUsed = channelUsed)
                    }
                    block(profile)
                }
                val msg = r.getOrElse { "失敗: ${it.message}" }
                _state.update { it.copy(lastResult = "$title: $msg", failed = r.isFailure) }
                AppState.add("メガネ", "$title: $msg")
            } finally {
                _state.update { it.copy(busy = false) }
                lock.unlock()
            }
        }
    }

    private suspend fun GlassesLink.Session.query(packet: MbbPacket) = reply(request(packet), packet.op)

    private suspend fun GlassesLink.Session.readInto(profile: EyewearProfile): List<String> {
        val got = ArrayList<String>()
        val responses = request(EyewearCommands.batteryRead())
        val battery = responses.mapNotNull { MbbBattery.of(it) }
            .maxByOrNull { listOfNotNull(it.left, it.right).size }
        val version = query(EyewearCommands.versionRead())
        val id = version?.let { EyewearCommands.modelId(it) }
        _state.update {
            GlassesState(busy = true, address = address, channelUsed = channelUsed, raw = it.raw,
                lastResult = it.lastResult, battery = battery, modelId = id,
                version = version?.let { p -> EyewearCommands.softwareVersion(p) },
                readAt = System.currentTimeMillis())
        }
        if (battery != null) got += "電池"
        if (version != null) got += "機器情報"
        if (battery == null && version == null) return got
        val tap = query(EyewearCommands.doubleTapRead(profile))
        if (tap != null) {
            _state.update { it.copy(doubleTap = readSides(tap, profile) { v -> TapAction.of(v) },
                answer = tap.switchValue(4, 0, 255)) }
            got += "ダブルタップ"
        }
        val wear = query(EyewearCommands.wearRead())?.switchValue()
        _state.update { it.copy(wear = wear) }
        if (wear != null) got += "装着検出"
        if (profile != EyewearProfile.EVIAN) return got
        val swipe = query(EyewearCommands.swipeRead())
        if (swipe != null) {
            _state.update { it.copy(swipe = Side.entries.associateWith { side -> SwipeAction.of(swipe.scalar(side.tag)) }) }
            got += "スワイプ"
        }
        val reject = query(EyewearCommands.holdRead())?.switchValue(4, 0, 255)
        val volume = query(EyewearCommands.volumeRead())?.switchValue()
        val multi = query(EyewearCommands.multiRead())?.switchValue()
        val pairing = query(EyewearCommands.pairRead())?.switchValue()
        val greeting = query(EyewearCommands.greetingRead())?.switchValue()
        val hosts = if (multi == true) PairedHost.complete(request(EyewearCommands.peersRead())) else emptyList()
        _state.update { it.copy(reject = reject, volume = volume, multi = multi, pairing = pairing, greeting = greeting, hosts = hosts) }
        if (multi != null) got += "2台同時接続"
        if (volume != null) got += "騒がしいときの音量"
        if (greeting != null) got += "挨拶"
        return got
    }

    /**
     * 返事は左右がタグ1と2（PairFree の解析では、Gentle Monster 型は問い合わせだけタグ3で、
     * 値は同じくタグ1と2で読む）。タグ1と2がなくタグ3に2バイトある返事が来たときだけ、それを左右とみなす（推測）。
     */
    private fun <T> readSides(p: MbbPacket, profile: EyewearProfile, conv: (Int?) -> T?): Map<Side, T?> {
        val l = p.scalar(1)
        val r = p.scalar(2)
        if (profile != EyewearProfile.GENTLE_MONSTER || l != null || r != null) return mapOf(Side.LEFT to conv(l), Side.RIGHT to conv(r))
        val v = p.field(3)
        return mapOf(
            Side.LEFT to conv(v?.getOrNull(0)?.toInt()?.and(0xff)),
            Side.RIGHT to conv(v?.getOrNull(1)?.toInt()?.and(0xff)),
        )
    }

    /** detail は診断画面から読むとき。返事の中身を（伏せるべき値は伏せて）記録に残す。 */
    fun readAll(context: Context, detail: Boolean = false) = run(context, "読み取り", detail) { profile ->
        val got = readInto(profile)
        // 診断画面から読むときだけ、まだ確かめていない設定の問い合わせも送る（どれも読むだけ。返事は記録に残る）
        if (detail && profile == EyewearProfile.EVIAN && got.isNotEmpty()) {
            for (probe in EyewearCommands.diagnosticProbes()) query(probe)
        }
        if (got.isEmpty()) "返事がありませんでした。型の選択か、つなぐ経路を変えて試してください" else "${got.joinToString("・")}を読めました"
    }

    /** 書き込んでから読み直し、変わったかで結果を決める。 */
    private fun write(context: Context, title: String, packet: MbbPacket, matches: (GlassesState) -> Boolean?) =
        run(context, title) { profile ->
            val old = _state.value
            check(old.readAt > 0L && matches(old) != null) { "対象の設定を再取得してください" }
            val version = query(EyewearCommands.versionRead()) ?: error("機器情報を再取得できません")
            val id = EyewearCommands.modelId(version)
            require(id == old.modelId && (isEvian(id) || (id == null && Settings(context).glassesAddress == address))) {
                "対象のメガネを確認できません。接続先を選び直してください"
            }
            val replies = request(packet)
            val acked = replies.any { it.service == packet.service && it.command == packet.command }
            _state.update { GlassesState(busy = true, address = address, channelUsed = channelUsed, raw = it.raw) }
            readInto(profile)
            when (matches(_state.value)) {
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
        write(context, "通話中のダブルタップを${if (answer) "応答" else "なし"}に", EyewearCommands.callDoubleTapWrite(answer)) { it.answer?.equals(answer) }

    fun setHoldReject(context: Context, on: Boolean) =
        write(context, "長押しで着信拒否を${if (on) "オン" else "オフ"}に", EyewearCommands.holdRejectWrite(on)) { it.reject?.equals(on) }

    fun setMulti(context: Context, on: Boolean) =
        write(context, "2台同時接続", EyewearCommands.multiWrite(on)) { it.multi?.equals(on) }

    fun setVolume(context: Context, on: Boolean) =
        write(context, "騒がしいときに音量を上げる", EyewearCommands.volumeWrite(on)) { it.volume?.equals(on) }

    fun setGreeting(context: Context, on: Boolean) =
        write(context, "装着したときの挨拶を${if (on) "オン" else "オフ"}に", EyewearCommands.greetingWrite(on)) { it.greeting?.equals(on) }

    fun changeHost(context: Context, selected: PairedHost, action: HostAction) =
        run(context, action.label) {
            val old = _state.value
            require(old.multi == true && old.hosts.any { it.sameDevice(selected) }) { "接続先を更新してください" }
            val version = query(EyewearCommands.versionRead())
            require(version != null && isEvian(EyewearCommands.modelId(version))) { "対象を確認できません" }
            val current = PairedHost.complete(request(EyewearCommands.peersRead()))
            val host = current.singleOrNull { it.sameDevice(selected) } ?: error("機器の一覧が変わりました")
            _state.update { it.copy(hosts = emptyList()) }
            request(host.command(action))
            val after = PairedHost.complete(request(EyewearCommands.peersRead()))
            _state.update { it.copy(hosts = after) }
            if (after.singleOrNull { it.sameDevice(host) }?.applied(action) == true) "反映されました"
            else "反映を確認できません。接続後に更新してください"
        }

    fun pair(context: Context) = run(context, "ペアリング") {
        val old = _state.value
        require(old.pairing == false && isEvian(old.modelId)) { "機器情報を更新してください" }
        val version = query(EyewearCommands.versionRead())
        require(version != null && isEvian(EyewearCommands.modelId(version))) { "対象を確認できません" }
        require(query(EyewearCommands.pairRead())?.switchValue() == false) { "現在の状態を確認できません" }
        request(EyewearCommands.pairNew())
        val active = query(EyewearCommands.pairRead())?.switchValue()
        _state.update { it.copy(pairing = active) }
        if (active == true) "新しい端末の Bluetooth 設定で HUAWEI Eyewear を選択してください"
        else "開始を確認できません。新しい端末の Bluetooth 設定をご確認ください"
    }
}
