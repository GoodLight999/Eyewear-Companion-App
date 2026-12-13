package io.github.goodlight999.eyewear.core

/** DownloadManager の同じ保存先への再試行は、最新の要求だけで判定する。 */
data class DownloadState(
    val id: Long, val active: Boolean, val successful: Boolean, val bytes: Long, val total: Long,
) {
    fun complete(length: Long): Boolean =
        successful && !active && length > 0 && bytes == length && (total <= 0 || total == length)
}

/**
 * 手で置いたファイル（取得の記録がないもの）を使ってよいか。配布元が答えた大きさと1バイトも違わないときだけ使う。
 * 大きさを確かめられなかったときは false（その場合も消さずに残す）。
 */
fun handPlacedMatches(localLength: Long, remoteLength: Long?): Boolean =
    localLength > 0 && remoteLength != null && remoteLength == localLength

/**
 * 端末のファイルを使ってよいか。取得の記録が完了を示していればそれで判定する。
 * 記録がないとき、または記録が失敗や中断のままのとき（そのあと手で置き直した場合など）は、
 * 大きさを確かめたときに残した印（marker）と今の大きさが一致すれば使う。取得中は使わない。
 */
fun localFileReady(length: Long, row: DownloadState?, marker: Long?): Boolean {
    if (length <= 0) return false
    if (row != null && row.complete(length)) return true
    if (row?.active == true) return false
    return marker == length
}
