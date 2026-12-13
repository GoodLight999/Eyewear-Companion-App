package io.github.goodlight999.eyewear.glasses

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import io.github.goodlight999.eyewear.core.DevicePick
import io.github.goodlight999.eyewear.core.MbbRedact
import io.github.goodlight999.eyewear.SppChannel
import io.github.goodlight999.eyewear.core.Mbb
import io.github.goodlight999.eyewear.core.MbbPacket
import io.github.goodlight999.eyewear.core.MbbStream
import io.github.goodlight999.eyewear.core.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/**
 * メガネの設定や電池を読み書きする、Huawei 独自の制御経路（MBB、SPP の上）。
 *
 * - 使うときだけつなぎ、終わったらすぐ切る（メガネとスマホの電池のため）
 * - 公式アプリ（AI Life / Audio Connect）がつながっていると、メガネはそちらとしか話さないことがある
 * - 送る前に Mbb.allowed で、初期化・更新・ログ取得などの危ない命令を必ず止める
 *
 * 初代（EVI-CG010）で動くことはまだ確かめていない。診断画面から読むときだけ、返事の中身を
 * （接続先のアドレスや名前などを伏せて）記録に残すので、実機で確かめる。
 */
class GlassesLink(context: Context) {
    private val app = context.applicationContext
    private val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter

    fun hasPermission(): Boolean =
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /**
     * ペアリング済みのメガネ。address が空なら、名前に Eyewear を含むものが1台のときだけ。
     * そういう機器がなければ、音楽用（A2DP）につながっている機器が1台だけのときにそれ。
     */
    @SuppressLint("MissingPermission")
    fun findGlasses(address: String): BluetoothDevice? {
        if (!hasPermission()) return null
        val bonded = runCatching { adapter?.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        if (address.isNotBlank()) return bonded.firstOrNull { it.address.equals(address, ignoreCase = true) }
        val connected = runCatching {
            app.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }.map { it.address }.toSet()
        }.getOrDefault(emptySet())
        val picked = DevicePick.pick(bonded.map { runCatching { it.name }.getOrNull() to it.address }, connected)
            ?: return null
        return bonded.firstOrNull { it.address == picked }
    }

    class Session internal constructor(
        private val socket: BluetoothSocket,
        private val incoming: Channel<MbbPacket>,
        private val log: (String) -> Unit,
        private val replyMs: Long,
        val channelUsed: String,
        val address: String,
    ) {
        /**
         * 1つ送って、同じ命令の返事を待つ。replyMs 以内に来た分をすべて返す（通知が混ざることがある）。
         */
        suspend fun request(p: MbbPacket): List<MbbPacket> {
            require(Mbb.allowed(p)) { "この命令は送りません: $p" }
            while (incoming.tryReceive().isSuccess) { /* 古い返事を捨てる */ }
            val frame = p.encode()
            if (p.op in listOf(Mbb.PREFERRED, Mbb.HOST_ACTION)) log("→ 接続先の変更")
            else log("→ ${frame.toHex()}  ($p)")
            withContext(Dispatchers.IO) {
                socket.outputStream.write(frame)
                socket.outputStream.flush()
            }
            val got = ArrayList<MbbPacket>()
            withTimeoutOrNull(replyMs) {
                while (true) {
                    val r = incoming.receiveCatching().getOrNull() ?: break
                    got += r
                    if (r.op == p.op) {
                        if (p.op != Mbb.PEERS) break
                        if (io.github.goodlight999.eyewear.core.PairedHost.complete(got).isNotEmpty()) break
                    }
                }
            }
            delay(GAP_MS)
            return got
        }

        fun reply(list: List<MbbPacket>, op: Int): MbbPacket? = list.firstOrNull { it.op == op }
    }

    /**
     * つないで block を実行し、必ず切る。つなげなければ例外の説明を返す。
     */
    @SuppressLint("MissingPermission")
    suspend fun <T> session(
        address: String,
        channel: SppChannel,
        replyMs: Long,
        log: (String) -> Unit,
        detail: Boolean = false,
        block: suspend Session.() -> T,
    ): Result<T> = runCatching {
        check(hasPermission()) { "近くのデバイスの権限がありません" }
        val dev = findGlasses(address) ?: error("ペアリング済みのメガネが見つかりません")
        val (socket, used) = connect(dev, channel, log)
        val incoming = Channel<MbbPacket>(128)
        coroutineScope {
            val reader: Job = launch(Dispatchers.IO) { readLoop(socket, incoming, log, detail) }
            try {
                Session(socket, incoming, log, replyMs, used, dev.address).block()
            } finally {
                runCatching { socket.close() }
                reader.cancel()
                log("切断しました")
            }
        }
    }

    /** detail のときは、返事の中身（MbbRedact で伏せたもの）と、読めなかったバイトの数と先頭を記録する。 */
    private fun readLoop(socket: BluetoothSocket, out: Channel<MbbPacket>, log: (String) -> Unit, detail: Boolean) {
        val stream = MbbStream()
        val buf = ByteArray(1024)
        try {
            val input = socket.inputStream
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                val before = stream.dropped
                for (p in stream.feed(buf, n)) {
                    when {
                        detail -> log("← ${MbbRedact.describe(p)}")
                        // 接続先の名称やアドレス、機器識別情報は記録に含めない。
                        p.op in listOf(Mbb.PEERS, Mbb.PREFERRED, Mbb.HOST_ACTION, Mbb.VERSION, 0x2B36) -> log("← 識別情報を省略")
                        else -> log("← $p")
                    }
                    out.trySend(p)
                }
                if (detail && stream.dropped > before) {
                    log("← 読めなかったバイト ${stream.dropped - before}（この受信の先頭 ${buf.copyOf(minOf(n, 4)).toHex()}、全${n}バイト）")
                }
            }
        } catch (_: IOException) {
            // 切断
        }
        out.close()
        if (stream.dropped > 0) log("読めなかったバイト: ${stream.dropped}")
    }

    @SuppressLint("MissingPermission")
    private suspend fun connect(dev: BluetoothDevice, channel: SppChannel, log: (String) -> Unit): Pair<BluetoothSocket, String> {
        val tries: List<Pair<String, () -> BluetoothSocket>> = buildList {
            val sdp = "SDP" to { dev.createRfcommSocketToServiceRecord(UUID.fromString(Mbb.SPP_UUID)) }
            fun ch(n: Int) = "${n}番" to { rfcomm(dev, n) }
            when (channel) {
                SppChannel.AUTO -> { add(sdp); add(ch(1)); add(ch(16)) }
                SppChannel.SDP -> add(sdp)
                SppChannel.CH1 -> add(ch(1))
                SppChannel.CH16 -> add(ch(16))
            }
        }
        var last: Throwable? = null
        for ((name, make) in tries) {
            log("つなぎます（$name）")
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val s = make()
                    // connect は失敗まで長く固まることがあるので、時間で打ち切る
                    val watchdog = CoroutineScope(Dispatchers.IO).launch {
                        delay(CONNECT_TIMEOUT_MS)
                        if (isActive) runCatching { s.close() }
                    }
                    try {
                        s.connect()
                        s
                    } catch (e: Exception) {
                        runCatching { s.close() }
                        throw e
                    } finally {
                        watchdog.cancel()
                    }
                }
            }
            r.onSuccess { log("つながりました（$name）"); return it to name }
            r.onFailure { last = it; log("つなげませんでした（$name）: ${it.message}") }
        }
        throw IOException("どの経路でもつなげませんでした。公式アプリが接続中でないか確かめてください", last)
    }

    /** 番号を指定して RFCOMM をつくる（Android の非公開メソッド。使えない端末では失敗する） */
    private fun rfcomm(dev: BluetoothDevice, n: Int): BluetoothSocket {
        val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
        return m.invoke(dev, n) as BluetoothSocket
    }

    companion object {
        const val GAP_MS = 35L
        const val CONNECT_TIMEOUT_MS = 8000L
    }
}
