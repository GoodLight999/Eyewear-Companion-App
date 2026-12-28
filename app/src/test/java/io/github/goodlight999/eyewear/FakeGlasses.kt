package io.github.goodlight999.eyewear

import android.bluetooth.BluetoothSocket
import io.github.goodlight999.eyewear.core.Mbb
import io.github.goodlight999.eyewear.core.MbbPacket
import io.github.goodlight999.eyewear.core.MbbStream
import io.github.goodlight999.eyewear.core.MbbTlv
import org.robolectric.Shadows
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * メガネ側の偽物。Robolectric の Bluetooth ソケットの向こうで、MBB の問い合わせに答える。
 * 値は公開解析に合わせた形で返す（実機の返事の細部は違うかもしれない）。
 */
class FakeGlasses(
    private val socket: BluetoothSocket,
    /** 01 07 の tag10。末尾6文字が機種の識別。 */
    var modelString: String = "HUAWEI Eyewear 000139",
    /** 何も返さない */
    var silent: Boolean = false,
    /** 0 なら一度に送る。n なら n バイトずつ区切って送る */
    var chunk: Int = 0,
    /** 毎回の返事の前に送るゴミ */
    var garbageBefore: ByteArray = ByteArray(0),
    /** 返事の前に電池の知らせ（01 27）を挟む */
    var notifyBeforeReply: Boolean = false,
    /** この数の問い合わせに答えたあと、接続を切る。-1 なら切らない */
    var dropAfterRequests: Int = -1,
) {
    val received = CopyOnWriteArrayList<MbbPacket>()
    val values = ConcurrentHashMap<String, Int>().apply {
        put("tapL", 0); put("tapR", 1); put("answer", 0)
        put("swipeL", 0); put("swipeR", 1); put("wear", 1); put("reject", 255)
        put("volume", 0); put("multi", 1); put("pairing", 0); put("greeting", 1)
    }
    val hostMacs = listOf(
        byteArrayOf(0xA1.toByte(), 0xB2.toByte(), 0xC3.toByte(), 0xD4.toByte(), 0xE5.toByte(), 0xF6.toByte()),
        byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66),
    )
    val hostNames = listOf("Pixel", "MacBook")
    val hostState = mutableListOf(1, 0)
    @Volatile var finished = false
        private set

    private val shadow = Shadows.shadowOf(socket)
    private val thread = Thread({ loop() }, "fake-glasses").apply { isDaemon = true }

    fun start(): FakeGlasses = apply { thread.start() }

    private fun loop() {
        val sink = shadow.outputStreamSink
        val feeder = shadow.inputStreamFeeder
        val stream = MbbStream()
        val buf = ByteArray(512)
        var connected = false
        var answered = 0
        try {
            while (true) {
                if (socket.isConnected) connected = true
                else if (connected) break
                if (dropAfterRequests in 0..answered) break
                val n = if (sink.available() > 0) sink.read(buf) else 0
                if (n <= 0) { Thread.sleep(5); continue }
                for (p in stream.feed(buf, n)) {
                    received += p
                    if (silent) continue
                    if (garbageBefore.isNotEmpty()) send(feeder, garbageBefore)
                    if (notifyBeforeReply) send(feeder, pkt(Mbb.BATTERY_NOTIFY, 1 to b(40)).encode())
                    for (r in respond(p)) send(feeder, r.encode())
                    answered++
                }
            }
        } catch (_: Exception) {
            // 相手が切った
        } finally {
            runCatching { feeder.close() }
            finished = true
        }
    }

    private fun send(out: java.io.OutputStream, bytes: ByteArray) {
        if (chunk <= 0) { out.write(bytes); out.flush(); return }
        var i = 0
        while (i < bytes.size) {
            val n = minOf(chunk, bytes.size - i)
            out.write(bytes, i, n); out.flush()
            i += n
        }
    }

    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun pkt(op: Int, vararg f: Pair<Int, ByteArray>) = MbbPacket(op shr 8, op and 0xff, f.map { MbbTlv(it.first, it.second) })
    private fun v(k: String) = values.getValue(k)
    private fun ack(op: Int) = listOf(pkt(op, 2 to b(0)))

    private fun respond(p: MbbPacket): List<MbbPacket> = when (p.op) {
        Mbb.VERSION -> listOf(pkt(p.op, 7 to "1.0.0.100".encodeToByteArray(), 10 to modelString.encodeToByteArray()))
        Mbb.BATTERY -> listOf(pkt(p.op, 1 to b(80), 2 to b(80, 82, 0), 3 to b(0, 0, 0)))
        Mbb.DOUBLE_TAP_READ -> listOf(pkt(p.op, 1 to b(v("tapL")), 2 to b(v("tapR")), 4 to b(v("answer"))))
        Mbb.SWIPE_READ -> listOf(pkt(p.op, 1 to b(v("swipeL")), 2 to b(v("swipeR"))))
        Mbb.WEAR_READ -> listOf(pkt(p.op, 1 to b(v("wear"))))
        Mbb.HOLD_READ -> listOf(pkt(p.op, 4 to b(v("reject"))))
        Mbb.NOISY_VOLUME_READ -> listOf(pkt(p.op, 1 to b(v("volume"))))
        Mbb.MULTIPOINT_READ -> listOf(pkt(p.op, 1 to b(v("multi"))))
        Mbb.PAIR_READ -> listOf(pkt(p.op, 1 to b(v("pairing"))))
        Mbb.GREETING_READ -> listOf(pkt(p.op, 1 to b(v("greeting"))))
        Mbb.QUIET_VOLUME_READ -> listOf(pkt(p.op, 1 to b(1)))
        Mbb.RING_READ -> listOf(pkt(p.op, 2 to b(p.scalar(1)!!, 1)))
        Mbb.LANGUAGE_READ -> listOf(pkt(p.op, 1 to "ja-JP".encodeToByteArray(), 2 to "ja-JP,en-US,zh-CN".encodeToByteArray()))
        Mbb.PEERS -> hostMacs.indices.map { i ->
            pkt(p.op, 2 to b(hostMacs.size), 3 to b(i), 4 to hostMacs[i], 5 to b(hostState[i]),
                7 to b(if (i == 0) 1 else 0), 8 to b(1), 9 to hostNames[i].encodeToByteArray())
        }
        Mbb.DOUBLE_TAP_SET -> {
            val t = p.tlvs.single()
            when (t.tag) { 1 -> values["tapL"] = t.scalar!!; 2 -> values["tapR"] = t.scalar!!; 4 -> values["answer"] = t.scalar!! }
            ack(p.op)
        }
        Mbb.SWIPE_SET -> { val t = p.tlvs.single(); values[if (t.tag == 1) "swipeL" else "swipeR"] = t.scalar!!; ack(p.op) }
        Mbb.WEAR_SET -> { values["wear"] = p.scalar(1)!!; ack(p.op) }
        Mbb.HOLD_SET -> { values["reject"] = p.scalar(4)!!; ack(p.op) }
        Mbb.NOISY_VOLUME_SET -> { values["volume"] = p.scalar(1)!!; ack(p.op) }
        Mbb.GREETING_SET -> { values["greeting"] = p.scalar(1)!!; ack(p.op) }
        Mbb.MULTIPOINT_SET -> { values["multi"] = p.scalar(1)!!; ack(p.op) }
        Mbb.PAIR_NEW -> { values["pairing"] = 1; ack(p.op) }
        Mbb.HOST_ACTION -> {
            val t = p.tlvs.single()
            val i = hostMacs.indexOfFirst { it.contentEquals(t.value) }
            if (i >= 0 && t.tag == 1) hostState[i] = 1
            if (i >= 0 && t.tag == 2) hostState[i] = 0
            ack(p.op)
        }
        else -> emptyList()
    }
}
