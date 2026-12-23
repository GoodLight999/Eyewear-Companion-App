package io.github.goodlight999.eyewear.core.online

/** 無料枠か有料枠か。 */
enum class OnlineTier { FREE, PAID }

/**
 * 送った音と受け取った音の長さを数え、無料枠の上限との近さと、有料枠の料金の目安を出す。
 * 料金は公式の料金表の数字から見積もるだけで、請求の正本は各社の管理画面。
 */
class OnlineUsage(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val lock = Any()
    private val recentInput = ArrayDeque<Pair<Long, Double>>() // (時刻ミリ秒, 秒)
    var inputSeconds = 0.0
        private set
    var outputSeconds = 0.0
        private set

    fun addInput(pcmBytes: Int, rate: Int) {
        val sec = pcmBytes / 2.0 / rate
        synchronized(lock) {
            inputSeconds += sec
            recentInput.addLast(clock() to sec)
            trim()
        }
    }

    /** 送った秒数と受け取った秒数を、同じ時点の値で読む。 */
    fun totals(): Pair<Double, Double> = synchronized(lock) { inputSeconds to outputSeconds }

    fun addOutput(pcmBytes: Int, rate: Int) {
        synchronized(lock) { outputSeconds += pcmBytes / 2.0 / rate }
    }

    private fun trim() {
        val since = clock() - 60_000
        while (recentInput.isNotEmpty() && recentInput.first().first < since) recentInput.removeFirst()
    }

    /** 直近1分に送った音の秒数。 */
    fun inputSecondsLastMinute(): Double = synchronized(lock) { trim(); recentInput.sumOf { it.second } }

    /** Gemini の、直近1分の入力トークンの見積もり（音1秒25トークン）。 */
    fun geminiInputTpm(): Int = (inputSecondsLastMinute() * GeminiLiveProtocol.TOKENS_PER_SECOND).toInt()

    companion object {
        /** 料金の目安（米ドル）。OpenAI は送った音の長さ、Gemini は送った音と受け取った音の長さで決まる。 */
        fun costUsd(provider: OnlineProvider, inputSec: Double, outputSec: Double, sourceTranscript: Boolean): Double =
            when (provider) {
                OnlineProvider.GEMINI ->
                    inputSec / 60 * GeminiLiveProtocol.PAID_INPUT_USD_PER_MIN + outputSec / 60 * GeminiLiveProtocol.PAID_OUTPUT_USD_PER_MIN
                OnlineProvider.OPENAI ->
                    inputSec / 60 * (OpenAiTranslateProtocol.USD_PER_MIN + if (sourceTranscript) OpenAiTranslateProtocol.TRANSCRIBE_USD_PER_MIN else 0.0)
            }
    }
}

/**
 * 断片で届く文字を、文の終わりごとにまとめる（記録に1文字ずつ並ばないように）。
 * 文の終わりの記号が来たら出し、来なくても [flush] で残りを出す。
 */
class TranscriptJoiner(private val maxChars: Int = 200) {
    private val sb = StringBuilder()

    fun add(fragment: String): List<String> {
        sb.append(fragment)
        val out = mutableListOf<String>()
        while (true) {
            // 半角の「.」は小数点や略語にも使うので、後ろに空白が来たときだけ文の終わりとみなす
            var end = -1
            for (i in sb.indices) {
                val c = sb[i]
                if (c == '.') {
                    if (i + 1 < sb.length && sb[i + 1].isWhitespace()) { end = i; break }
                } else if (c in ENDS) { end = i; break }
            }
            if (end < 0) break
            // 「。」のあとに閉じかっこが続くならそれも含める
            var cut = end + 1
            while (cut < sb.length && sb[cut] in CLOSERS) cut++
            val line = sb.substring(0, cut).trim()
            sb.delete(0, cut)
            if (line.isNotEmpty()) out += line
        }
        if (sb.length >= maxChars) flush()?.let { out += it }
        return out
    }

    fun flush(): String? {
        val line = sb.toString().trim()
        sb.setLength(0)
        return line.ifEmpty { null }
    }

    val isEmpty: Boolean get() = sb.isBlank()

    companion object {
        private const val ENDS = "。．！？!?"
        private const val CLOSERS = "」』）)\"'”’"
    }
}
