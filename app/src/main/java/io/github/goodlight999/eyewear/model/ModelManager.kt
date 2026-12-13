package io.github.goodlight999.eyewear.model

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import java.io.File

/**
 * モデルの置き場所と取得。
 * 取得は DownloadManager に任せる（画面を閉じても続き、途中で切れても再開できる）。
 */
class ModelManager(private val context: Context) {
    private val root: File = File(context.getExternalFilesDir(null), "models").apply { mkdirs() }
    private val dm = context.getSystemService(DownloadManager::class.java)

    fun dir(spec: ModelSpec): File = File(root, spec.id).apply { mkdirs() }

    fun file(spec: ModelSpec, name: String): File = File(dir(spec), name)

    fun isReady(spec: ModelSpec): Boolean = spec.files.all {
        val f = file(spec, it.name)
        f.exists() && f.length() > 0
    }

    /** 足りないファイルだけ取りに行く。 */
    fun download(spec: ModelSpec, wifiOnly: Boolean) {
        for (mf in spec.files) {
            val target = file(spec, mf.name)
            if (target.exists() && target.length() > 0) continue
            if (isQueued(target)) continue
            val req = DownloadManager.Request(Uri.parse(mf.url))
                .setTitle("${spec.label}: ${mf.name}")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationUri(Uri.fromFile(target))
                .setAllowedOverMetered(!wifiOnly)
                .setAllowedOverRoaming(false)
            dm.enqueue(req)
        }
    }

    private fun isQueued(target: File): Boolean {
        val q = DownloadManager.Query().setFilterByStatus(
            DownloadManager.STATUS_PENDING or DownloadManager.STATUS_RUNNING or DownloadManager.STATUS_PAUSED
        )
        dm.query(q)?.use { c ->
            val col = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
            while (c.moveToNext()) {
                val uri = if (col >= 0) c.getString(col) else null
                if (uri != null && Uri.parse(uri).path == target.absolutePath) return true
            }
        }
        return false
    }

    /** 取得中の進み具合（0〜1）。取得していなければ null。 */
    fun progress(spec: ModelSpec): Float? {
        var total = 0L
        var done = 0L
        var active = false
        val q = DownloadManager.Query()
        dm.query(q)?.use { c ->
            val uriCol = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
            val totCol = c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val soFarCol = c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val stCol = c.getColumnIndex(DownloadManager.COLUMN_STATUS)
            val dirPath = dir(spec).absolutePath
            while (c.moveToNext()) {
                val uri = if (uriCol >= 0) c.getString(uriCol) else null
                val path = uri?.let { Uri.parse(it).path } ?: continue
                if (!path.startsWith(dirPath)) continue
                val st = c.getInt(stCol)
                if (st == DownloadManager.STATUS_RUNNING || st == DownloadManager.STATUS_PENDING || st == DownloadManager.STATUS_PAUSED) active = true
                total += c.getLong(totCol).coerceAtLeast(0)
                done += c.getLong(soFarCol).coerceAtLeast(0)
            }
        }
        if (!active) return null
        return if (total > 0) done.toFloat() / total else 0f
    }

    fun delete(spec: ModelSpec) {
        dir(spec).deleteRecursively()
    }

    fun usedBytes(spec: ModelSpec): Long = dir(spec).listFiles()?.sumOf { it.length() } ?: 0L
}
