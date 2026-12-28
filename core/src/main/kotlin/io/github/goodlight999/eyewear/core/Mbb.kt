package io.github.goodlight999.eyewear.core

/**
 * Huawei のイヤホン・メガネが Bluetooth の SPP（RFCOMM）で話す制御の約束事（通称 MBB）。
 *
 * 枠の形: 5A | 長さ u16 BE | 00 | サービス | コマンド | TLV... | CRC16 u16 BE
 * - 長さは 00 からTLVの終わりまでのバイト数（= 1 + 2 + TLVの合計）
 * - CRC は CRC-16/XMODEM（多項式 1021、初期値 0、反転なし）を先頭の 5A から TLV の終わりまでにかける
 * - TLV は 型 u8 | 長さ u8 | 値
 *
 * 出典は公開の解析（PairFree の docs/huawei/PROTOCOL.md と test_vectors.json、OpenFreebuds、HuaweiPods）。
 * 初代 HUAWEI Eyewear（EVI-CG010）での実機確認はまだ。
 */
class MbbTlv(val tag: Int, val value: ByteArray = ByteArray(0)) {
    val scalar: Int? get() = if (value.size == 1) value[0].toInt() and 0xff else null
    override fun toString(): String = "$tag:${value.toHex()}"
}

class MbbPacket(val service: Int, val command: Int, val tlvs: List<MbbTlv>) {
    val op: Int get() = (service shl 8) or command
    fun field(tag: Int): ByteArray? = tlvs.firstOrNull { it.tag == tag }?.value
    fun scalar(tag: Int): Int? = tlvs.firstOrNull { it.tag == tag }?.scalar

    fun encode(): ByteArray {
        val body = ArrayList<Byte>()
        body += 0
        body += service.toByte()
        body += command.toByte()
        for (t in tlvs) {
            require(t.tag in 0..255 && t.value.size <= 255) { "TLV が大きすぎます" }
            body += t.tag.toByte()
            body += t.value.size.toByte()
            for (b in t.value) body += b
        }
        val out = ByteArray(3 + body.size + 2)
        out[0] = 0x5A
        out[1] = (body.size shr 8).toByte()
        out[2] = body.size.toByte()
        for (i in body.indices) out[3 + i] = body[i]
        val crc = Mbb.crc16(out, 0, 3 + body.size)
        out[out.size - 2] = (crc shr 8).toByte()
        out[out.size - 1] = crc.toByte()
        return out
    }

    override fun toString(): String = "%02X %02X %s".format(service, command, tlvs.joinToString(" "))

    companion object {
        fun read(op: Int, vararg tags: Int) = MbbPacket(op shr 8, op and 0xff, tags.map { MbbTlv(it) })
        fun write(op: Int, vararg fields: Pair<Int, Int>) =
            MbbPacket(op shr 8, op and 0xff, fields.map { (t, v) -> MbbTlv(t, byteArrayOf(v.toByte())) })
    }
}

object Mbb {
    const val SPP_UUID = "00001101-0000-1000-8000-00805F9B34FB"
    const val MAX_BODY = 4096

    // 使うコマンド（サービス << 8 | コマンド）
    const val VERSION = 0x0107
    const val BATTERY = 0x0108
    const val BATTERY_NOTIFY = 0x0127
    const val DOUBLE_TAP_SET = 0x011F
    const val DOUBLE_TAP_READ = 0x0120
    const val GREETING_SET = 0x2B0E
    const val GREETING_READ = 0x2B0F
    const val WEAR_SET = 0x2B10
    const val WEAR_READ = 0x2B11
    const val HOLD_SET = 0x2B16
    const val HOLD_READ = 0x2B17
    const val SWIPE_SET = 0x2B1E
    const val SWIPE_READ = 0x2B1F
    /** 静かなときに通話音量を下げる（Eyewear II の記録。初代が答えるかは診断で確かめる） */
    const val QUIET_VOLUME_READ = 0x2B23
    /** 鳴らして探す、の状態（問い合わせは tag1 に左右 0 / 1、返事は tag2 に左右と状態） */
    const val RING_READ = 0x2B5E
    /** 挨拶の言語（サービス 0C）。問い合わせは tag1・2・3 */
    const val LANGUAGE_READ = 0x0C02
    const val MULTIPOINT_READ = 0x2B2F
    const val MULTIPOINT_SET = 0x2B2E
    const val PEERS = 0x2B31
    const val PREFERRED = 0x2B32
    const val HOST_ACTION = 0x2B33
    const val NOISY_VOLUME_READ = 0x2B88
    const val NOISY_VOLUME_SET = 0x2B87
    const val PAIR_READ = 0x2B8F
    const val PAIR_NEW = 0x2B90

    /** アプリで使う操作と値だけを送信する。 */
    fun allowed(p: MbbPacket): Boolean {
        if (p.service !in 0..255 || p.command !in 0..255) return false
        val f = p.tlvs.singleOrNull()
        val tags = p.tlvs.map { it.tag }
        if (p.tlvs.all { it.value.isEmpty() }) return when (p.op) {
            VERSION -> tags == listOf(7, 10)
            BATTERY -> tags == listOf(1, 2, 3) || tags == listOf(1)
            DOUBLE_TAP_READ -> tags in listOf(listOf(1, 2), listOf(3))
            HOLD_READ -> tags in listOf(listOf(1, 2), listOf(1, 2, 3))
            SWIPE_READ -> tags == listOf(1, 2)
            WEAR_READ, GREETING_READ, MULTIPOINT_READ, PEERS, NOISY_VOLUME_READ, PAIR_READ, QUIET_VOLUME_READ -> tags == listOf(1)
            LANGUAGE_READ -> tags == listOf(1, 2, 3)
            else -> false
        }
        if (f != null && f.value.size == 6) return when (p.op) {
            PREFERRED -> f.tag == 1
            HOST_ACTION -> f.tag in listOf(1, 2, 4, 5)
            else -> false
        }
        val value = f?.scalar ?: return false
        return when (p.op) {
            DOUBLE_TAP_SET -> (f.tag in 1..2 && TapAction.of(value) != null) ||
                (f.tag == 4 && value in listOf(0, 255))
            SWIPE_SET -> f.tag in 1..2 && SwipeAction.of(value) != null
            HOLD_SET -> f.tag == 4 && value in listOf(0, 255)
            WEAR_SET, MULTIPOINT_SET, NOISY_VOLUME_SET, GREETING_SET -> f.tag == 1 && value in 0..1
            RING_READ -> f.tag == 1 && value in 0..1
            PAIR_NEW -> f.tag == 1 && value == 1
            else -> false
        }
    }

    fun crc16(data: ByteArray, from: Int = 0, to: Int = data.size): Int {
        var crc = 0
        for (i in from until to) {
            crc = crc xor ((data[i].toInt() and 0xff) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
                crc = crc and 0xffff
            }
        }
        return crc
    }

    /** 枠ひとつを読む。形が崩れていれば null。 */
    fun decode(frame: ByteArray): MbbPacket? {
        if (frame.size < 8 || frame[0] != 0x5A.toByte()) return null
        val len = ((frame[1].toInt() and 0xff) shl 8) or (frame[2].toInt() and 0xff)
        if (len < 3 || frame.size != len + 5) return null
        val crc = ((frame[frame.size - 2].toInt() and 0xff) shl 8) or (frame[frame.size - 1].toInt() and 0xff)
        if (crc16(frame, 0, frame.size - 2) != crc) return null
        if (frame[3] != 0.toByte()) return null
        val service = frame[4].toInt() and 0xff
        val command = frame[5].toInt() and 0xff
        val tlvs = ArrayList<MbbTlv>()
        var i = 6
        val end = frame.size - 2
        while (i < end) {
            if (i + 2 > end) return null
            val tag = frame[i].toInt() and 0xff
            val n = frame[i + 1].toInt() and 0xff
            if (i + 2 + n > end) return null
            tlvs += MbbTlv(tag, frame.copyOfRange(i + 2, i + 2 + n))
            i += 2 + n
        }
        return MbbPacket(service, command, tlvs)
    }
}

/**
 * 流れてくるバイト列を枠に切り分ける。途中で切れた枠は次の入力とつなぐ。壊れた枠は捨てて 5A を探し直す。
 *
 * 長さを信じて待っている先頭が、実はまぎれ込んだゴミだと、後ろの本物の枠が出てこない。
 * そこで、4バイト目（必ず 00）が違う先頭はその場で捨てる。それでも見分けられない先頭は、
 * 問い合わせの返事を待ちきったときに [resync] で捨てる（読みの区切り方で結果が変わらないように、
 * 届いたバイトだけで先頭を見限ることはしない）。読む側と問い合わせる側の両方から触るので同期する。
 */
class MbbStream {
    private var buf = ByteArray(0)
    var dropped = 0
        private set

    @Synchronized
    fun feed(bytes: ByteArray, n: Int = bytes.size): List<MbbPacket> {
        buf += bytes.copyOf(n)
        return drain()
    }

    /**
     * 待っている途中の先頭を枠ではなかったとみなして1バイト捨て、残りから枠を探し直す。
     * 返事を待ちきってもまだ先頭が欠けているときに呼ぶ。
     */
    @Synchronized
    fun resync(): List<MbbPacket> {
        if (buf.isEmpty()) return emptyList()
        dropped += 1
        buf = buf.copyOfRange(1, buf.size)
        return drain()
    }

    /** 待っている途中の枠があるか。 */
    @get:Synchronized
    val pending: Boolean get() = buf.isNotEmpty()

    private fun drain(): List<MbbPacket> {
        val out = ArrayList<MbbPacket>()
        while (true) {
            val start = buf.indexOf(0x5A.toByte())
            if (start < 0) { dropped += buf.size; buf = ByteArray(0); break }
            if (start > 0) { dropped += start; buf = buf.copyOfRange(start, buf.size) }
            if (buf.size < 3) break
            val len = ((buf[1].toInt() and 0xff) shl 8) or (buf[2].toInt() and 0xff)
            val badControl = buf.size >= 4 && buf[3] != 0.toByte()
            if (len < 3 || len > Mbb.MAX_BODY || badControl) { dropped += 1; buf = buf.copyOfRange(1, buf.size); continue }
            if (buf.size < len + 5) break
            val frame = buf.copyOfRange(0, len + 5)
            val p = Mbb.decode(frame)
            if (p == null) { dropped += 1; buf = buf.copyOfRange(1, buf.size); continue }
            out += p
            buf = buf.copyOfRange(len + 5, buf.size)
        }
        return out
    }
}

/** 電池の返事（01 08 と知らせの 01 27）。tag1 = 全体（最小）、tag2 = 左・右・充電部、tag3 = 充電中かどうか。 */
data class MbbBattery(val global: Int?, val left: Int?, val right: Int?, val case: Int?, val charging: List<Boolean>) {
    companion object {
        private fun pct(b: Byte?): Int? = b?.toInt()?.and(0xff)?.takeIf { it in 0..100 }

        fun of(p: MbbPacket): MbbBattery? {
            if (p.op != Mbb.BATTERY && p.op != Mbb.BATTERY_NOTIFY) return null
            val g = p.field(1)?.firstOrNull()
            val parts = p.field(2)
            val ch = p.field(3)?.map { it.toInt() == 1 }.orEmpty()
            if (g == null && parts == null) return null
            return MbbBattery(pct(g), pct(parts?.getOrNull(0)), pct(parts?.getOrNull(1)), pct(parts?.getOrNull(2)), ch)
        }
    }
}

/**
 * どの型のメガネとして話すか。初代 HUAWEI Eyewear（EVI-CG010）は HuaweiPods が「Evian、型番の識別 000139」として扱い、
 * Audio Connect の「HUAWEI Eyewear (2022)」（ZCA0）の操作を既定にする。
 * 実機で返事がおかしければ、GENTLE_MONSTER（AI Life の古い型、ZC01）に切り替えて試せる。
 */
enum class EyewearProfile(val label: String, val doubleTapReadTags: IntArray) {
    EVIAN("初代 HUAWEI Eyewear（Audio Connect の型）", intArrayOf(1, 2)),
    GENTLE_MONSTER("Gentle Monster 型（AI Life の古い型）", intArrayOf(3)),
}

/** ダブルタップに割り当てられる動作。値は公開解析のもの。 */
enum class TapAction(val wire: Int, val label: String) {
    ASSISTANT(0, "音声アシスタント"),
    PLAY_PAUSE(1, "再生・一時停止"),
    NONE(0xFF, "なし");

    companion object { fun of(v: Int?): TapAction? = entries.firstOrNull { it.wire == v } }
}

enum class SwipeAction(val wire: Int, val label: String) {
    VOLUME(0, "音量"),
    TRACK(1, "曲送り"),
    NONE(0xFF, "なし");

    companion object { fun of(v: Int?): SwipeAction? = entries.firstOrNull { it.wire == v } }
}

enum class Side(val tag: Int, val label: String) { LEFT(1, "左"), RIGHT(2, "右") }

/** メガネに送る枠を作る。書き込みは1か所ずつ（片側だけの TLV）で、決まった値しか作らない。 */
object EyewearCommands {
    fun batteryRead() = MbbPacket.read(Mbb.BATTERY, 1, 2, 3)
    /** tag7 = ソフトの版、tag10 = 型番の文字列（末尾6文字が識別 ID）。 */
    fun versionRead() = MbbPacket.read(Mbb.VERSION, 7, 10)
    fun multiRead() = MbbPacket.read(Mbb.MULTIPOINT_READ, 1)
    fun multiWrite(on: Boolean) = MbbPacket.write(Mbb.MULTIPOINT_SET, 1 to if (on) 1 else 0)
    fun volumeRead() = MbbPacket.read(Mbb.NOISY_VOLUME_READ, 1)
    fun volumeWrite(on: Boolean) = MbbPacket.write(Mbb.NOISY_VOLUME_SET, 1 to if (on) 1 else 0)
    fun peersRead() = MbbPacket.read(Mbb.PEERS, 1)
    fun pairRead() = MbbPacket.read(Mbb.PAIR_READ, 1)
    fun pairNew() = MbbPacket.write(Mbb.PAIR_NEW, 1 to 1)
    fun doubleTapRead(profile: EyewearProfile) = MbbPacket.read(Mbb.DOUBLE_TAP_READ, *profile.doubleTapReadTags)
    fun doubleTapWrite(side: Side, action: TapAction) = MbbPacket.write(Mbb.DOUBLE_TAP_SET, side.tag to action.wire)
    /** 通話中のダブルタップで出る（tag4: 0 = 出る、FF = なし）。Audio Connect の型だけ。 */
    fun callDoubleTapWrite(answer: Boolean) = MbbPacket.write(Mbb.DOUBLE_TAP_SET, 4 to if (answer) 0 else 0xFF)
    fun swipeRead() = MbbPacket.read(Mbb.SWIPE_READ, 1, 2)
    fun swipeWrite(side: Side, action: SwipeAction) = MbbPacket.write(Mbb.SWIPE_SET, side.tag to action.wire)
    fun wearRead() = MbbPacket.read(Mbb.WEAR_READ, 1)
    fun wearWrite(on: Boolean) = MbbPacket.write(Mbb.WEAR_SET, 1 to if (on) 1 else 0)
    fun holdRead() = MbbPacket.read(Mbb.HOLD_READ, 1, 2)
    /** 長押しで着信を断る（tag4: 0 = 断る、FF = なし）。 */
    fun holdRejectWrite(on: Boolean) = MbbPacket.write(Mbb.HOLD_SET, 4 to if (on) 0 else 0xFF)
    /** 装着したときの挨拶（tag1: 1 = オン、0 = オフ）。PairFree の記録では初代と Eyewear II で同じ形。 */
    fun greetingRead() = MbbPacket.read(Mbb.GREETING_READ, 1)
    fun greetingWrite(on: Boolean) = MbbPacket.write(Mbb.GREETING_SET, 1 to if (on) 1 else 0)

    /**
     * 診断用。長押しの返事の形を確かめるため、問い合わせにタグ3も付けて丸ごと記録する（読むだけ）。
     * PairFree の解析では、Eyewear II は 2B 17 にタグ1・2・3で問い合わせ、左のタグ1に 9 = 着信拒否、FF = なしで返す。
     * 初代が同じ形で返すなら、holdRead のタグ4の読み方と holdRejectWrite の書き方を直す必要がある。
     */
    fun holdProbe() = MbbPacket.read(Mbb.HOLD_READ, 1, 2, 3)
    /** 診断用（読むだけ）。静かなときに通話音量を下げる設定。 */
    fun quietVolumeRead() = MbbPacket.read(Mbb.QUIET_VOLUME_READ, 1)
    /** 診断用（読むだけ。鳴らさない）。side は 0 = 左、1 = 右。鳴らす・止めるは 2B 5D で、これは送らない。 */
    fun ringRead(side: Int) = MbbPacket.write(Mbb.RING_READ, 1 to side)
    /** 診断用（読むだけ）。挨拶の言語と、選べる言語の一覧。書き込み（0C 01）は返事の形を見てから足す。 */
    fun languageRead() = MbbPacket.read(Mbb.LANGUAGE_READ, 1, 2, 3)
    /** 診断画面の「読む」で、ふだんの読み取りのあとに送る問い合わせ（どれも読むだけ）。 */
    fun diagnosticProbes() = listOf(holdProbe(), quietVolumeRead(), ringRead(0), ringRead(1), languageRead())

    /** 型番の文字列（01 07 の tag10）の末尾6文字。初代は 000139 のはず。 */
    fun modelId(p: MbbPacket): String? {
        if (p.op != Mbb.VERSION) return null
        val s = p.field(10)?.decodeToString()?.trim { it <= ' ' || it == '\u0000' } ?: return null
        return if (s.length >= 6) s.takeLast(6) else null
    }

    fun softwareVersion(p: MbbPacket): String? =
        if (p.op == Mbb.VERSION) p.field(7)?.decodeToString()?.trim { it <= ' ' || it == '\u0000' } else null

    const val FIRST_GEN_MODEL_ID = "000139"
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

fun String.hexToBytes(): ByteArray {
    val s = filter { !it.isWhitespace() }
    require(s.length % 2 == 0)
    return ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** ZCA0 はアプリ内の分類。機器の応答とは区別する。 */
fun isEvian(id: String?) = id == EyewearCommands.FIRST_GEN_MODEL_ID

fun MbbPacket.switchValue(tag: Int = 1, on: Int = 1, off: Int = 0): Boolean? =
    when (scalar(tag)) { on -> true; off -> false; else -> null }


enum class HostAction(val label: String, val tag: Int) {
    CONNECT("接続", 1), DISCONNECT("切断", 2), AUTO_ON("自動接続をオン", 4),
    AUTO_OFF("自動接続をオフ", 5), PREFER("優先端末に設定", 1)
}

class PairedHost private constructor(
    val index: Int, val total: Int, val name: String, val status: Int?, val preferred: Boolean?,
    val automatic: Boolean?, private val mac: ByteArray,
) {
    val label get() = "$name · " + mac.take(2).reversed().toByteArray().toHex().uppercase()
    fun sameDevice(other: PairedHost) = mac.contentEquals(other.mac)
    fun applied(action: HostAction): Boolean? = when (action) {
        HostAction.CONNECT -> status?.let { it > 0 }
        HostAction.DISCONNECT -> status?.let { it == 0 }
        HostAction.AUTO_ON -> automatic
        HostAction.AUTO_OFF -> automatic?.not()
        HostAction.PREFER -> preferred
    }

    fun command(action: HostAction): MbbPacket {
        require(applied(action) == false)
        val op = if (action == HostAction.PREFER) Mbb.PREFERRED else Mbb.HOST_ACTION
        return MbbPacket(op shr 8, op and 255, listOf(MbbTlv(action.tag, mac.copyOf())))
    }

    companion object {
        private fun MbbPacket.num(tag: Int): Int? {
            val data = field(tag) ?: return null
            if (data.size !in 1..2) return null
            return data.fold(0) { n, b -> n * 256 + (b.toInt() and 255) }
        }

        fun parse(packet: MbbPacket): PairedHost? {
            if (packet.op != Mbb.PEERS) return null
            val count = packet.num(2)?.takeIf { it in 1..16 } ?: return null
            val index = packet.num(3)?.takeIf { it in 0 until count } ?: return null
            val mac = packet.field(4)?.takeIf { it.size == 6 } ?: return null
            val name = packet.field(9)?.decodeToString()?.substringBefore('\u0000')
                ?.filterNot { it.isISOControl() }?.trim()?.take(48)
            fun flag(tag: Int) = packet.num(tag)?.takeIf { it in 0..1 }?.let { it == 1 }
            return PairedHost(index, count, name.orEmpty().ifBlank { "機器 ${index + 1}" },
                packet.num(5), flag(7), flag(8), mac.copyOf())
        }

        fun complete(packets: List<MbbPacket>): List<PairedHost> {
            val hosts = packets.mapNotNull { parse(it) }.associateBy { it.index }.values.sortedBy { it.index }
            if (hosts.any { it.total != hosts.size } || hosts.distinctBy { it.mac.toHex() }.size != hosts.size)
                return emptyList()
            return hosts
        }
    }
}
