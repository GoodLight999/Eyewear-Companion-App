package io.github.goodlight999.eyewear.core

/** モデルの1ファイルが、いまどの段階にあるか。 */
enum class FileStage { READY, RUNNING, QUEUED, WAITING_WIFI, WAITING_NETWORK, RETRYING, FAILED, ABSENT }

/**
 * 1ファイルの状況。[total] が分からないとき（0 以下）は [approxBytes] で進み具合を見積もる。
 * [failure] は DownloadManager の COLUMN_REASON（失敗のときだけ意味がある）。
 */
data class FileProgress(
    val stage: FileStage,
    val bytes: Long = 0,
    val total: Long = 0,
    val approxBytes: Long = 0,
    val failure: Int = 0,
)

/** モデル（複数ファイル）全体の状況。画面と翻訳の開始判定の両方がこれを見る。 */
sealed interface ModelStatus {
    data class Ready(val bytes: Long) : ModelStatus
    /** [note] は止まっている理由（Wi-Fi 待ちなど）。動いているときは null。 */
    data class Downloading(val fraction: Float, val note: String?) : ModelStatus
    data class Failed(val reason: String) : ModelStatus
    data object Absent : ModelStatus
}

object ModelProgress {
    fun aggregate(files: List<FileProgress>): ModelStatus {
        if (files.isNotEmpty() && files.all { it.stage == FileStage.READY }) {
            return ModelStatus.Ready(files.sumOf { it.bytes.coerceAtLeast(0) })
        }
        val moving = setOf(FileStage.RUNNING, FileStage.QUEUED, FileStage.WAITING_WIFI, FileStage.WAITING_NETWORK, FileStage.RETRYING)
        if (files.any { it.stage in moving }) {
            var done = 0L
            var total = 0L
            for (f in files) {
                val size = if (f.total > 0) f.total else f.approxBytes.coerceAtLeast(1)
                total += size
                done += when (f.stage) {
                    FileStage.READY -> size
                    FileStage.ABSENT, FileStage.FAILED -> 0
                    else -> f.bytes.coerceIn(0, size)
                }
            }
            val note = when {
                files.any { it.stage == FileStage.WAITING_WIFI } -> "Wi-Fi を待っています"
                files.any { it.stage == FileStage.WAITING_NETWORK } -> "通信を待っています"
                files.any { it.stage == FileStage.RETRYING } -> "通信が切れたので、やり直しを待っています"
                files.none { it.stage == FileStage.RUNNING } -> "順番を待っています"
                else -> null
            }
            return ModelStatus.Downloading(if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f, note)
        }
        files.firstOrNull { it.stage == FileStage.FAILED }?.let { return ModelStatus.Failed(failureText(it.failure)) }
        return ModelStatus.Absent
    }

    /** DownloadManager の失敗理由（COLUMN_REASON）を言葉にする。HTTP の番号はそのまま返ってくる。 */
    fun failureText(reason: Int): String = when (reason) {
        1006 -> "端末の空きが足りません"
        1007 -> "保存先が見つかりません"
        1001 -> "ファイルに書き込めませんでした"
        1004 -> "通信が途中で切れました"
        1008 -> "途中から再開できませんでした"
        1005 -> "転送先が多すぎます"
        1002 -> "配布元が予期しない返事をしました"
        1009 -> "同じ名前のファイルがすでにあります"
        in 400..599 -> "配布元が HTTP $reason を返しました"
        else -> "理由は分かりません（$reason）"
    }
}

/** 選んだモデルが使えないとき、同じ種類で使えるものに切り替える。どれも使えなければ null。 */
object ModelChoice {
    fun <T> pick(wanted: T, all: List<T>, ready: (T) -> Boolean): T? =
        if (ready(wanted)) wanted else all.firstOrNull { it != wanted && ready(it) }
}
