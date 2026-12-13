package io.github.goodlight999.eyewear

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Mode { IDLE, TRANSLATING, AGENT_LISTENING, AGENT_WAITING }

data class LogLine(val time: String, val kind: String, val text: String)

/** 画面とサービスで共有する状態。 */
object AppState {
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.JAPAN)

    private val _mode = MutableStateFlow(Mode.IDLE)
    val mode: StateFlow<Mode> = _mode

    private val _log = MutableStateFlow<List<LogLine>>(emptyList())
    val log: StateFlow<List<LogLine>> = _log

    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    fun setMode(m: Mode) { _mode.value = m }
    fun setStatus(s: String) { _status.value = s }

    fun add(kind: String, text: String) {
        val line = LogLine(synchronized(fmt) { fmt.format(Date()) }, kind, text)
        _log.update { (it + line).takeLast(300) }
    }

    fun clear() { _log.value = emptyList() }

    /**
     * 入力テスト中は、メガネや Bluetooth から届いた呼び出しを記録するだけで、エージェントは起こさない。
     * 診断画面を開いているあいだだけ true にする（保存はしない）。
     */
    private val _inputTest = MutableStateFlow(false)
    val inputTest: StateFlow<Boolean> = _inputTest
    fun setInputTest(on: Boolean) { _inputTest.value = on; lastInputAt = 0L }

    @Volatile private var lastInputAt = 0L

    /** 入力テスト中の呼び出しを1件記録する。前回からの間隔も書く。 */
    fun recordInput(source: String, detail: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        val gap = if (lastInputAt == 0L) "" else "（前回から %.1f 秒）".format((now - lastInputAt) / 1000.0)
        lastInputAt = now
        add("入力", "$source: $detail$gap")
    }
}
