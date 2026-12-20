package io.github.goodlight999.eyewear.model

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import io.github.goodlight999.eyewear.core.DownloadState
import io.github.goodlight999.eyewear.core.FileProgress
import io.github.goodlight999.eyewear.core.FileStage
import io.github.goodlight999.eyewear.core.ModelProgress
import io.github.goodlight999.eyewear.core.ModelStatus
import io.github.goodlight999.eyewear.core.handPlacedMatches
import io.github.goodlight999.eyewear.core.localFileReady
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * モデルの置き場所と取得。
 * 取得は DownloadManager に任せる（画面を閉じても続き、途中で切れても再開できる）。
 * 手で置いたファイル（取得の記録がないもの）は、「取得」を押したときに配布元へ大きさだけ問い合わせ、
 * 1バイトも違わなければそのまま使う。違えば取り直し、確かめられなければ消さずに残す。
 *
 * 取得を頼んだときの番号（DownloadManager の ID）はファイルごとに保存しておき、状況はその番号で問い合わせる。
 * 順番待ちのあいだは DownloadManager が保存先をまだ返さないため、保存先で探すと「取得していない」に見えてしまう。
 * 番号の記録がない昔の取得だけ、保存先で探す（見つけたら番号を記録する）。
 */
class ModelManager(private val context: Context) {
    private val root: File = File(context.getExternalFilesDir(null), "models").apply { mkdirs() }
    private val dm = context.getSystemService(DownloadManager::class.java)
    private val records = context.getSharedPreferences("model_downloads", Context.MODE_PRIVATE)

    fun dir(spec: ModelSpec): File = File(root, spec.id).apply { mkdirs() }

    fun file(spec: ModelSpec, name: String): File = File(dir(spec), name)

    private class Row(val state: DownloadState, val status: Int, val reason: Int)

    private fun recordedId(target: File): Long = records.getLong(target.absolutePath, -1L)

    private fun record(target: File, id: Long?) {
        records.edit().apply { if (id == null) remove(target.absolutePath) else putLong(target.absolutePath, id) }.commit()
    }

    /** 各ファイルの最新の取得の行。キーは保存先の絶対パス。 */
    private fun rows(specs: Collection<ModelSpec>): Map<String, Row> {
        val targets = specs.flatMap { s -> s.files.map { file(s, it.name) } }
        val out = HashMap<String, Row>()
        val byId = targets.mapNotNull { t -> recordedId(t).takeIf { it >= 0 }?.let { it to t.absolutePath } }.toMap()
        if (byId.isNotEmpty()) {
            read(DownloadManager.Query().setFilterById(*byId.keys.toLongArray())) { id, _, row ->
                byId[id]?.let { out[it] = row }
            }
        }
        // 番号の記録がなく、ファイルだけあるもの（前の版で頼んだ取得、または手で置いたもの）
        val legacy = targets.filter { recordedId(it) < 0 && it.exists() && !markerMatches(it) }.associateBy { it.absolutePath }
        if (legacy.isNotEmpty()) {
            val newest = HashMap<String, Pair<Long, Row>>()
            read(DownloadManager.Query()) { id, path, row ->
                if (path != null && path in legacy && id > (newest[path]?.first ?: -1L)) newest[path] = id to row
            }
            for ((path, pair) in newest) {
                out[path] = pair.second
                record(legacy.getValue(path), pair.first)
            }
        }
        return out
    }

    private fun read(query: DownloadManager.Query, each: (Long, String?, Row) -> Unit) {
        val cursor = dm.query(query) ?: error("取得状況を確認できません")
        cursor.use { c ->
            val uri = c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
            val id = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val status = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val reason = c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
            val bytes = c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val total = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            while (c.moveToNext()) {
                val st = c.getInt(status)
                val key = c.getLong(id)
                val row = Row(
                    DownloadState(
                        // 終わり（成功・失敗）以外はすべて進行中として扱う。頼んだ直後の行を「なし」と見て二重に頼まないため
                        key, st != DownloadManager.STATUS_SUCCESSFUL && st != DownloadManager.STATUS_FAILED,
                        st == DownloadManager.STATUS_SUCCESSFUL, c.getLong(bytes), c.getLong(total),
                    ),
                    st, c.getInt(reason),
                )
                each(key, c.getString(uri)?.let { Uri.parse(it).path }, row)
            }
        }
    }

    private fun markerMatches(target: File): Boolean = runCatching {
        val marker = File(target.path + ".size")
        marker.isFile && marker.readText().toLongOrNull() == target.length()
    }.getOrDefault(false)

    private fun ready(target: File, row: DownloadState?): Boolean {
        if (!target.isFile) return false
        val length = target.length()
        // 完了確認後はシステムのダウンロード履歴が消えても使えるようにする。
        val marker = File(target.path + ".size")
        val ok = localFileReady(length, row, if (marker.isFile) marker.readText().toLongOrNull() else null)
        if (ok && row != null && row.complete(length) && (!marker.isFile || marker.readText() != length.toString())) {
            marker.writeText(length.toString())
        }
        return ok
    }

    private fun progressOf(target: File, approx: Long, row: Row?): FileProgress {
        if (ready(target, row?.state)) return FileProgress(FileStage.READY, target.length(), target.length(), approx)
        val stage = when (row?.status) {
            DownloadManager.STATUS_RUNNING -> FileStage.RUNNING
            DownloadManager.STATUS_PENDING -> FileStage.QUEUED
            DownloadManager.STATUS_PAUSED -> when (row.reason) {
                DownloadManager.PAUSED_QUEUED_FOR_WIFI -> FileStage.WAITING_WIFI
                DownloadManager.PAUSED_WAITING_FOR_NETWORK -> FileStage.WAITING_NETWORK
                DownloadManager.PAUSED_WAITING_TO_RETRY -> FileStage.RETRYING
                else -> FileStage.QUEUED
            }
            DownloadManager.STATUS_FAILED -> FileStage.FAILED
            null, DownloadManager.STATUS_SUCCESSFUL -> FileStage.ABSENT
            else -> FileStage.QUEUED
        }
        return FileProgress(stage, row?.state?.bytes ?: 0, row?.state?.total ?: 0, approx, row?.reason ?: 0)
    }

    /** モデルごとの状況。問い合わせは全部まとめて1〜2回。重いのでメインスレッドで呼ばない。 */
    fun statuses(specs: Collection<ModelSpec>): Map<String, ModelStatus> {
        val rows = runCatching { rows(specs) }.getOrElse { emptyMap() }
        return specs.associate { s ->
            // 消している最中などにファイルが消えても落ちないように、読めなければ「なし」とする
            s.id to runCatching {
                ModelProgress.aggregate(s.files.map { f ->
                    val target = file(s, f.name)
                    progressOf(target, f.approxBytes, rows[target.absolutePath])
                })
            }.getOrDefault(ModelStatus.Absent)
        }
    }

    fun status(spec: ModelSpec): ModelStatus = statuses(listOf(spec)).getValue(spec.id)

    fun isReady(spec: ModelSpec): Boolean = status(spec) is ModelStatus.Ready

    /** 取得を始める。戻り値は記録に残す一言（手で置いたファイルを確かめた結果など）。 */
    suspend fun download(spec: ModelSpec, wifiOnly: Boolean): List<String> = withContext(Dispatchers.IO) {
        gate.withLock {
            // 続けて押されても、前の確認と取得の登録が終わってから今の状況を読み直す（同じファイルを二重に取らない）。
            val notes = ArrayList<String>()
            val rows = rows(listOf(spec))
            for (mf in spec.files) {
                currentCoroutineContext().ensureActive()
                val target = file(spec, mf.name)
                val row = rows[target.absolutePath]
                if (row?.state?.active == true || ready(target, row?.state)) continue
                if (target.isFile && target.length() > 0) {
                    val length = target.length()
                    val modified = target.lastModified()
                    val remote = remoteLength(mf.url)
                    currentCoroutineContext().ensureActive()
                    if (target.length() != length || target.lastModified() != modified) {
                        notes += "${mf.name}: 確認中にファイルが変わりました。再度確認してください"
                        continue
                    }
                    if (handPlacedMatches(target.length(), remote)) {
                        File(target.path + ".size").writeText(target.length().toString())
                        notes += "${mf.name}: 端末にあるファイルの大きさが配布元と一致したので、そのまま使います"
                        continue
                    }
                    if (remote == null) {
                        notes += "${mf.name}: 端末にあるファイルを配布元と比べられなかったので、消さずに残しました。通信できるときにもう一度押してください"
                        continue
                    }
                    notes += "${mf.name}: 端末にあるファイルの大きさが配布元と違うので、取り直します"
                }
                // 前の取得が失敗のまま残っていれば片づけてから頼み直す
                row?.let { dm.remove(it.state.id) }
                File(target.path + ".size").delete()
                if (target.exists() && !target.delete()) error("取得途中のファイルを削除できません")
                val req = DownloadManager.Request(Uri.parse(mf.url))
                    .setTitle("${spec.label}: ${mf.name}")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setDestinationUri(Uri.fromFile(target))
                    .setAllowedOverMetered(!wifiOnly)
                    .setAllowedOverRoaming(false)
                if (wifiOnly) req.setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI)
                record(target, dm.enqueue(req))
            }
            notes
        }
    }

    /** 取得を取り消す。終わったファイルは残し（次に取得を押したとき使う）、途中のファイルは消す。 */
    suspend fun cancel(spec: ModelSpec) = withContext(Dispatchers.IO) {
        gate.withLock {
            val rows = rows(listOf(spec))
            for (mf in spec.files) {
                val target = file(spec, mf.name)
                val row = rows[target.absolutePath]
                if (ready(target, row?.state)) continue
                row?.let { dm.remove(it.state.id) }
                record(target, null)
                File(target.path + ".size").delete()
                target.delete()
            }
        }
    }

    /**
     * 配布元のファイルの大きさ。中身は取らず HEAD だけ送る。
     * Hugging Face は転送先へ移す前の返事に X-Linked-Size を付けるので、あればそれを使う。分からなければ null。
     */
    private fun remoteLength(url: String): Long? = runCatching {
        var u = URL(url)
        repeat(6) {
            val c = (u.openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 10_000
            }
            try {
                val code = c.responseCode
                if (code != 200 && code !in listOf(301, 302, 303, 307, 308)) return null
                c.getHeaderField("X-Linked-Size")?.toLongOrNull()?.takeIf { it > 0 }?.let { return it }
                when (code) {
                    in 300..399 -> u = URL(u, c.getHeaderField("Location") ?: return null)
                    in 200..299 -> return c.contentLengthLong.takeIf { it > 0 }
                    else -> return null
                }
            } finally {
                c.disconnect()
            }
        }
        null
    }.getOrNull()

    /** 保存したモデルを消す。取得中のものがあれば先に止める。 */
    suspend fun delete(spec: ModelSpec) = withContext(Dispatchers.IO) {
        gate.withLock {
            val rows = runCatching { rows(listOf(spec)) }.getOrElse { emptyMap() }
            for (mf in spec.files) {
                val target = file(spec, mf.name)
                rows[target.absolutePath]?.let { if (it.state.active) dm.remove(it.state.id) }
                record(target, null)
            }
            dir(spec).deleteRecursively()
        }
    }

    fun usedBytes(spec: ModelSpec): Long = dir(spec).listFiles()?.sumOf { it.length() } ?: 0L

    private companion object {
        /** 画面ごとに ModelManager を作っても、取得の確認と登録は一つずつ行う。 */
        val gate = Mutex()
    }
}
