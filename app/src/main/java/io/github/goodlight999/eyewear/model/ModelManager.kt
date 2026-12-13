package io.github.goodlight999.eyewear.model

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import java.io.File
import io.github.goodlight999.eyewear.core.DownloadState

/**
 * モデルの置き場所と取得。
 * 取得は DownloadManager に任せる（画面を閉じても続き、途中で切れても再開できる）。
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
        if (row == null) return length > 0 && marker.isFile && marker.readText().toLongOrNull() == length
        if (!row.complete(length)) return false
        if (!marker.isFile || marker.readText() != length.toString()) marker.writeText(length.toString())
        return true
    }

    fun isReady(spec: ModelSpec): Boolean = runCatching {
        val rows = downloads(spec)
        spec.files.all {
            val target = file(spec, it.name)
            ready(target, rows[target.absolutePath])
        }
    }.getOrDefault(false)

    fun download(spec: ModelSpec, wifiOnly: Boolean) {
        val rows = downloads(spec)
        for (mf in spec.files) {
            val target = file(spec, mf.name)
            val row = rows[target.absolutePath]
            if (row?.active == true || ready(target, row)) continue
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
    }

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
}
