package io.github.goodlight999.eyewear.core

/** DownloadManager の同じ保存先への再試行は、最新の要求だけで判定する。 */
data class DownloadState(
    val id: Long, val active: Boolean, val successful: Boolean, val bytes: Long, val total: Long,
) {
    fun complete(length: Long): Boolean =
        successful && !active && length > 0 && bytes == length && (total <= 0 || total == length)
}
