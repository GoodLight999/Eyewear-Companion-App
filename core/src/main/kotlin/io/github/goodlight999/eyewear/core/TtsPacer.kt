package io.github.goodlight999.eyewear.core

import io.github.goodlight999.eyewear.core.online.CatchUpSpeed

/**
 * 文を読み上げるのにかかる時間（等倍の秒）の見積もり。
 *
 * はじめは文字の数から見積もる（漢字・かな・ハングルは1秒に [WIDE_PER_SEC] 字、ほかの文字と数字は1秒に [NARROW_PER_SEC] 字。
 * 句読点と空白は数えない）。実際に読み上げた時間がわかったら、言語ごとに見積もりを直していく（[learn]）。
 */
class SpeechDuration {
    private val scale = HashMap<String, Double>()

    fun estimateSec(text: String, lang: String): Double = rawSec(text) * (scale[lang] ?: 1.0)

    /** [text] を速さ [rate] で読み上げたら [playedMs] かかった、と覚える。短すぎる文と、ありえない値は使わない。 */
    fun learn(text: String, lang: String, playedMs: Long, rate: Float) {
        val raw = rawSec(text)
        if (raw < MIN_LEARN_SEC || playedMs <= 0 || rate <= 0f) return
        val r = (playedMs / 1000.0 * rate / raw).coerceIn(MIN_SCALE, MAX_SCALE)
        scale[lang] = scale[lang]?.let { it * (1 - LEARN_WEIGHT) + r * LEARN_WEIGHT } ?: r
    }

    fun scaleOf(lang: String): Double = scale[lang] ?: 1.0

    companion object {
        /** 漢字・かな・ハングルを等倍で1秒に読む字数（Open JTalk で日本語の文を読ませて測った値は 4.1〜4.8、全体で 4.42）。 */
        const val WIDE_PER_SEC = 4.4
        /** ほかの文字と数字を等倍で1秒に読む字数（英語の読み上げはおよそ1分に160語、1語に5字前後）。 */
        const val NARROW_PER_SEC = 13.0
        private const val MIN_LEARN_SEC = 0.5
        private const val LEARN_WEIGHT = 0.3
        private const val MIN_SCALE = 0.4
        private const val MAX_SCALE = 2.5

        fun rawSec(text: String): Double {
            var s = 0.0
            for (ch in text) {
                if (ch.isWhitespace() || !(ch.isLetterOrDigit() || ch == 'ー')) continue
                s += if (wide(ch)) 1.0 / WIDE_PER_SEC else 1.0 / NARROW_PER_SEC
            }
            return s
        }

        private fun wide(ch: Char): Boolean = ch == 'ー' || when (Character.UnicodeScript.of(ch.code)) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
            else -> false
        }
    }
}

/**
 * 端末の読み上げ（TextToSpeech）の順番待ちと、溜まったときの追いつき。
 *
 * 端末の読み上げは1回の読み上げ（文）の途中で速さを変えられないので、文ごとに速さを決める。
 * 文は読み上げ側に2つまでしか渡さない（鳴っている文と、その次の文。途切れずに続けるため）。残りはここで待たせ、
 * 次の文を渡すときに、その文がどれだけ遅れて鳴り始めそうかを見積もって速さを決める。
 *
 * 遅れ: 文が鳴り始めそうな時刻から、「訳の声を順に流したとき」に鳴り始めるはずの時刻を引いたもの。
 * 1つの訳の2文目以降は、前の文を等倍で読み終わる時刻に鳴るはずとみなす（ふだんの速さが等倍より遅いときは、ふだんの速さで読み終わる時刻。
 * 遅めの設定で1つの訳を読んでいるだけで、遅れたとみなさないように）。待っている文のうち、ふだんの速さで読み進めたときに
 * いちばん遅れる文の遅れで決める（長い訳の後ろに次の訳が届いたら、すぐ追いつき始める）。オンライン翻訳の「溜まり」と同じ考え方なので、
 * 速さの切り替えも同じ [CatchUpSpeed]（2秒を超えたら最大の速さ、0.3秒を下回ったら、ふだんの速さ）を使う。
 * 速さは2段だけで、途中の速さは使わない。読み上げがすべて終わって静かになったら、ふだんの速さに戻す。
 *
 * 時刻はミリ秒（[now] に渡す値）。スレッドからは呼び出し側が守る（このクラスは鍵を持たない）。
 */
class TtsPacer(
    private val submit: (item: Item, rate: Float, flush: Boolean) -> Boolean,
    private val duration: SpeechDuration = SpeechDuration(),
) {
    class Item(
        val id: String,
        val text: String,
        val lang: String,
        val base: Float,
        val max: Float,
        /** 等倍で流したときに鳴り始めるはずの時刻（ミリ秒）。 */
        val dueMs: Long,
        /** 等倍で読むのにかかる見積もり（秒）。 */
        val estSec: Double,
        /** 呼び出し側の値（声の選び方など）。 */
        val extra: Any?,
    )

    private class Playing(val item: Item, val rate: Float) {
        var startedMs: Long = -1
    }

    private val waiting = ArrayDeque<Item>()
    private val engine = ArrayList<Playing>()
    private var catchUp: CatchUpSpeed? = null
    private var flushNext = false
    private var seq = 0L

    /** 読み上げ中か、待っている文がある。 */
    val busy: Boolean get() = engine.isNotEmpty() || waiting.isNotEmpty()

    /** いまの速さ（ふだんか最大）。 */
    val rate: Float? get() = catchUp?.rate

    /** すべて読み終わって静かになったとき。 */
    var onIdle: (() -> Unit)? = null

    /**
     * 1つの訳（または返事）を文に分けたもの [parts] を加える。[flush] なら、いま読んでいるものと待っているものを捨てて読む。
     * [max] が [base] 以下なら追いつかない。
     */
    fun add(parts: List<String>, lang: String, base: Float, max: Float, nowMs: Long, flush: Boolean = false, extra: Any? = null) {
        if (parts.isEmpty()) return
        if (flush) {
            waiting.clear(); engine.clear(); catchUp?.reset()
            flushNext = true
        }
        var due = nowMs
        for (p in parts) {
            val est = duration.estimateSec(p, lang)
            waiting.addLast(Item("tts-${++seq}", p, lang, base, max, due, est, extra))
            due += (est * 1000 / minOf(1f, base)).toLong()
        }
        pump(nowMs)
    }

    fun onStart(id: String, nowMs: Long) {
        engine.firstOrNull { it.item.id == id }?.let { if (it.startedMs < 0) it.startedMs = nowMs }
        pump(nowMs)
    }

    /** 読み終わり（[completed] が false なら途中で止められた）。知らない [id] は無視する。 */
    fun onDone(id: String, nowMs: Long, completed: Boolean = true) {
        val i = engine.indexOfFirst { it.item.id == id }
        if (i < 0) return
        val p = engine.removeAt(i)
        if (completed && p.startedMs >= 0) duration.learn(p.item.text, p.item.lang, nowMs - p.startedMs, p.rate)
        if (!busy) {
            catchUp?.reset()
            onIdle?.invoke()
        } else {
            pump(nowMs)
        }
    }

    /** すべて止める（待っているものも捨てる）。 */
    fun clear() {
        waiting.clear(); engine.clear(); catchUp?.reset()
        flushNext = false
    }

    private fun pump(nowMs: Long) {
        while (waiting.isNotEmpty() && engine.size < AHEAD) {
            val lagSec = worstLagSec(nowMs)
            val item = waiting.removeFirst()
            val cu = catchUp?.takeIf { it.base == item.base && it.max == maxOf(item.base, item.max) }
                ?: CatchUpSpeed(item.base, item.max).also { catchUp = it }
            val rate = cu.update(lagSec)
            // 読み上げ側が断ったら、次の文で捨てる指示を引き継ぐ（前の読み上げを止め損ねないように）
            if (submit(item, rate, flushNext)) {
                engine += Playing(item, rate)
                flushNext = false
            }
        }
        if (!busy) catchUp?.reset()
    }

    /** 待っている文をふだんの速さで順に読んだとき、いちばん遅れる文の遅れ（秒）。 */
    private fun worstLagSec(nowMs: Long): Double {
        var t = startAfterMs(nowMs).toDouble()
        var worst = Double.NEGATIVE_INFINITY
        for (w in waiting) {
            worst = maxOf(worst, (t - w.dueMs) / 1000.0)
            t += w.estSec * 1000 / w.base
        }
        return worst
    }

    /** いま読み上げ側にある文がすべて読み終わる見込みの時刻。 */
    private fun startAfterMs(nowMs: Long): Long {
        var t = nowMs.toDouble()
        for (p in engine) {
            val full = p.item.estSec * 1000 / p.rate
            t += if (p.startedMs >= 0) (full - (nowMs - p.startedMs)).coerceAtLeast(0.0) else full
        }
        return t.toLong()
    }

    companion object {
        /** 読み上げ側に一度に渡す文の数（鳴っている文と、その次）。 */
        const val AHEAD = 2
    }
}
