package io.github.goodlight999.eyewear.model

import android.content.Context
import io.github.goodlight999.eyewear.AppState
import io.github.goodlight999.eyewear.core.ModelStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * モデルの取得・取り消し・削除の受け付け。アプリ全体で一つ。
 * 画面を回したり閉じたりしても、頼んだ処理は途中で切れない（画面ではなくアプリの寿命で動かす）。
 * 同じモデルへの操作は、前の操作が終わるまで受け付けない（ボタンも押せなくなる）。
 */
object ModelJobs {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _busy = MutableStateFlow<Map<String, String>>(emptyMap())
    /** 処理中のモデルの ID と、その処理の名前（「確認中」「取り消し中」など）。 */
    val busy: StateFlow<Map<String, String>> = _busy

    private val _status = MutableStateFlow<Map<String, ModelStatus>>(emptyMap())
    val status: StateFlow<Map<String, ModelStatus>> = _status

    private fun begin(spec: ModelSpec, what: String): Boolean {
        var started = false
        _busy.update { if (spec.id in it) it else { started = true; it + (spec.id to what) } }
        return started
    }

    private fun run(context: Context, spec: ModelSpec, what: String, block: suspend (ModelManager) -> Unit): Boolean {
        if (!begin(spec, what)) return false
        val app = context.applicationContext
        scope.launch {
            val models = ModelManager(app)
            try {
                block(models)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppState.add("取得失敗", "${spec.label}: ${e.message.orEmpty()}")
            } finally {
                _busy.update { it - spec.id }
                refreshNow(models)
            }
        }
        return true
    }

    fun download(context: Context, spec: ModelSpec, wifiOnly: Boolean = true) =
        run(context, spec, "確認中") { m -> m.download(spec, wifiOnly).forEach { AppState.add("モデル", it) } }

    /** まとめて取得する。すでに保存済み・取得中のものは飛ばす。受け付けた数を返す。 */
    fun downloadAll(context: Context, specs: Collection<ModelSpec>, wifiOnly: Boolean = true): Int {
        val now = _status.value
        return specs.distinctBy { it.id }.count { s ->
            now[s.id] !is ModelStatus.Ready && now[s.id] !is ModelStatus.Downloading && download(context, s, wifiOnly)
        }
    }

    fun cancel(context: Context, spec: ModelSpec) =
        run(context, spec, "取り消し中") { m -> m.cancel(spec); AppState.add("モデル", "${spec.label} の取得を取り消しました") }

    fun delete(context: Context, spec: ModelSpec) =
        run(context, spec, "削除中") { m -> m.delete(spec); AppState.add("モデル", "${spec.label} を消しました") }

    /** 取得の状況を読み直す。画面が見えているあいだ、1秒ごとに呼ばれる。 */
    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) { refreshNow(ModelManager(context.applicationContext)) }

    private fun refreshNow(models: ModelManager) {
        runCatching { models.statuses(ModelCatalog.ALL) }.onSuccess { _status.value = it }
    }
}
