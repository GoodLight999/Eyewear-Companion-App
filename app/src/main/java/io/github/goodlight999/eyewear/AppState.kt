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
        val line = LogLine(fmt.format(Date()), kind, text)
        _log.update { (it + line).takeLast(300) }
    }

    fun clear() { _log.value = emptyList() }
}
