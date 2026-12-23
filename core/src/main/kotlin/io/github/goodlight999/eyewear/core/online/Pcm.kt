package io.github.goodlight999.eyewear.core.online

import kotlin.math.roundToInt

/** -1〜1 の音を 16bit リトルエンディアンのバイト列に。 */
fun floatToPcm16(samples: FloatArray): ByteArray {
    val out = ByteArray(samples.size * 2)
    for (i in samples.indices) {
        val v = (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt()
        out[2 * i] = (v and 0xff).toByte()
        out[2 * i + 1] = ((v shr 8) and 0xff).toByte()
    }
    return out
}

/**
 * 16kHz を 24kHz に直す（OpenAI は 24kHz しか受け付けない）。
 * 直線で補うだけの簡単なもの。続けて渡したフレームのつなぎ目が切れないよう、前のフレームの最後の音を覚えておく（1サンプル遅れる）。
 */
class Upsampler16to24 {
    private var last = 0f
    private var phase = 0 // 次に出す点の位置（入力の 1/3 サンプル単位、前のフレームの最後の音が 0）

    fun process(input: FloatArray): FloatArray {
        if (input.isEmpty()) return input
        // y[0] = 前のフレームの最後、y[1..n] = 今回
        val n = input.size
        val out = ArrayList<Float>(n * 3 / 2 + 2)
        var p = phase
        while (p < 3 * n) {
            val i = p / 3
            val frac = (p % 3) / 3f
            val a = if (i == 0) last else input[i - 1]
            val b = input[i]
            out += a + (b - a) * frac
            p += 2
        }
        phase = p - 3 * n
        last = input[n - 1]
        return out.toFloatArray()
    }

    fun reset() { last = 0f; phase = 0 }
}

/** 決まった長さ（[chunkBytes]）ずつに区切って渡す。 */
class Chunker(private val chunkBytes: Int) {
    private val buf = java.io.ByteArrayOutputStream(chunkBytes * 2)

    fun add(pcm: ByteArray): List<ByteArray> {
        buf.write(pcm)
        if (buf.size() < chunkBytes) return emptyList()
        val all = buf.toByteArray()
        buf.reset()
        val out = mutableListOf<ByteArray>()
        var off = 0
        while (all.size - off >= chunkBytes) {
            out += all.copyOfRange(off, off + chunkBytes)
            off += chunkBytes
        }
        if (off < all.size) buf.write(all, off, all.size - off)
        return out
    }

    /** 残りを全部出す。 */
    fun drain(): ByteArray? {
        if (buf.size() == 0) return null
        return buf.toByteArray().also { buf.reset() }
    }

    fun reset() = buf.reset()
}
