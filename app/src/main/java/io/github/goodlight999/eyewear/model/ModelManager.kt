package io.github.goodlight999.eyewear.model

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import io.github.goodlight999.eyewear.core.DownloadState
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
 */
class ModelManager(private val context: Context) {
    private val root: File = File(context.getExternalFilesDir(null), "models").apply { mkdirs() }
    private val dm = context.getSystemService(DownloadManager::class.java)

    fun dir(spec: ModelSpec): File = File(root, spec.id).apply { mkdirs() }

    fun file(spec: ModelSpec, name: String): File = File(dir(spec), name)

    private fun downloads(spec: ModelSpec): Map<String, DownloadState> {
        val paths = spec.files.map { file(spec, it.name).absolutePath }.toSet()
        val rows = mutableMapOf<String, DownloadState>()
        val cursor = dm.query(DownloadManager.Query()) ?: error("取得状況を確認できません")
        cursor.use { c ->
            val uri = c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
            val id = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val status = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val bytes = c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val total = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            while (c.moveToNext()) {
                val path = c.getString(uri)?.let { Uri.parse(it).path } ?: continue
                if (path !in paths) continue
                val key = c.getLong(id)
                if (key <= (rows[path]?.id ?: -1L)) continue
                val st = c.getInt(status)
                rows[path] = DownloadState(
                    key, st == DownloadManager.STATUS_PENDING || st == DownloadManager.STATUS_RUNNING ||
                        st == DownloadManager.STATUS_PAUSED,
                    st == DownloadManager.STATUS_SUCCESSFUL, c.getLong(bytes), c.getLong(total),
                )
            }
        }
        return rows
    }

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

    fun isReady(spec: ModelSpec): Boolean = runCatching {
        val rows = downloads(spec)
        spec.files.all {
            val target = file(spec, it.name)
            ready(target, rows[target.absolutePath])
        }
    }.getOrDefault(false)

    /** 取得を始める。戻り値は記録に残す一言（手で置いたファイルを確かめた結果など）。 */
    suspend fun download(spec: ModelSpec, wifiOnly: Boolean): List<String> = withContext(Dispatchers.IO) {
        gate.withLock {
            // 続けて押されても、前の確認と取得の登録が終わってから今の状況を読み直す（同じファイルを二重に取らない）。
            val notes = ArrayList<String>()
            val rows = downloads(spec)
            for (mf in spec.files) {
                currentCoroutineContext().ensureActive()
                val target = file(spec, mf.name)
                val row = rows[target.absolutePath]
                if (row?.active == true || ready(target, row)) continue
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
                File(target.path + ".size").delete()
                if (target.exists() && !target.delete()) error("取得途中のファイルを削除できません")
                val req = DownloadManager.Request(Uri.parse(mf.url))
                    .setTitle("${spec.label}: ${mf.name}")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setDestinationUri(Uri.fromFile(target))
                    .setAllowedOverMetered(!wifiOnly)
                    .setAllowedOverRoaming(false)
                if (wifiOnly) req.setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI)
                dm.enqueue(req)
            }
            notes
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

    fun progress(spec: ModelSpec): Float? {
        val rows = runCatching { downloads(spec) }.getOrNull()?.values ?: return null
        if (rows.none { it.active }) return null
        val total = rows.sumOf { it.total.coerceAtLeast(0L) }
        val done = rows.sumOf { it.bytes.coerceAtLeast(0L) }
        return if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    }

    fun delete(spec: ModelSpec) {
        dir(spec).deleteRecursively()
    }

    fun usedBytes(spec: ModelSpec): Long = dir(spec).listFiles()?.sumOf { it.length() } ?: 0L

    private companion object {
        /** 画面ごとに ModelManager を作っても、取得の確認と登録は一つずつ行う。 */
        val gate = Mutex()
    }
}
