package io.github.goodlight999.eyewear.core

/**
 * 自動操作で打ち込んだ文章を送る手順。
 *
 * 送信ボタンを押せた（true）ときだけ送れたとみなす。ボタンがまだない（null）ときも、
 * 押しても受け付けられなかった（false）ときも、待ちを続けて押し直す。
 * 待ちが尽きたら、キーボードの送信を一度だけ試す。
 */
suspend fun sendByButtonOrEnter(
    pressSend: () -> Boolean?,
    pressEnter: () -> Boolean?,
    now: () -> Long,
    pause: suspend (Long) -> Unit,
    timeoutMs: Long = 3000,
    stepMs: Long = 250,
): Boolean {
    val end = now() + timeoutMs
    while (now() < end) {
        if (pressSend() == true) return true
        pause(stepMs)
    }
    return pressEnter() == true
}
