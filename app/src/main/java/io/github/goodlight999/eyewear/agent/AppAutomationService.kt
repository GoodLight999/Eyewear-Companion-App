package io.github.goodlight999.eyewear.agent

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.goodlight999.eyewear.core.AgentTarget
import io.github.goodlight999.eyewear.core.sendByButtonOrEnter
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed class AutomationResult {
    data class Reply(val text: String, val complete: Boolean) : AutomationResult()
    data class Failed(val reason: String, val attempted: Boolean = false) : AutomationResult()
}

/**
 * ユーザー補助で公式アプリを操作する。
 * 1. アプリを開く → 2. 入力欄に文章を入れる → 3. 送信ボタンを押す
 * 4. 停止ボタンが消えて画面の文字が落ち着くまで待つ → 5. 増えた文字を返事として読み取る
 *
 * 画面の作りはアプリの更新で変わるので、部品は「名前・説明・位置」で緩く探す。
 * 画面ロック中は他のアプリを操作できないため、呼び出し側が CLI などに切り替える。
 */
class AppAutomationService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // イベントは使わない（必要なときだけ画面を読む）。対象は4アプリに絞ってある。
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** 画面が点いていてロックも解除されているときだけ操作できる。 */
    fun canOperate(): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        val km = getSystemService(KeyguardManager::class.java)
        return pm.isInteractive && !km.isKeyguardLocked
    }

    suspend fun ask(
        target: AgentTarget,
        text: String,
        timeoutMs: Long,
        goHome: Boolean,
        onProgress: (String) -> Unit = {},
    ): AutomationResult = lock.withLock {
        if (target == AgentTarget.MUSE) return AutomationResult.Failed("Messenger の送信相手を確認できないため、手動で送信してください")
        if (!canOperate()) return AutomationResult.Failed("画面がロックされています")
        val app = AgentApps.of(target)
        val launch = packageManager.getLaunchIntentForPackage(app.packageName)
            ?: return AutomationResult.Failed("${target.label}のアプリが入っていません")
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        startActivity(launch)

        try {
            onProgress("${target.label}を開いています")
            val input = waitFor(8000) { root(app)?.let { findInput(it) } }
                ?: return AutomationResult.Failed("${target.label}の入力欄が見つかりませんでした")

            // 送る前の画面の文字を覚えておき、あとで増えた分を返事とみなす
            val before = collectTexts(root(app))

            if (!input.isShowingHintText && !input.text.isNullOrBlank()) {
                return AutomationResult.Failed("入力済みの文章があるため中止しました", attempted = true)
            }
            input.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            input.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            if (!input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                return AutomationResult.Failed("${target.label}の入力欄に書き込めませんでした")
            }
            delay(400)

            // 送信ボタンは押せたときだけ送れたとみなし、押せなければ押し直す。
            // 3秒たっても押せなければキーボードの送信で試す
            val sent = sendByButtonOrEnter(
                pressSend = send@{
                    val r = root(app) ?: return@send null
                    val field = findInput(r) ?: return@send null
                    if (field.text?.toString() != text) return@send null
                    findSend(r, field)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                },
                pressEnter = {
                    root(app)?.let { findInput(it) }
                        ?.takeIf { it.text?.toString() == text }
                        ?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                },
                now = System::currentTimeMillis,
                pause = { delay(it) },
            )
            if (!sent) return AutomationResult.Failed("${target.label}の送信を確認できませんでした", attempted = true)
            onProgress("${target.label}の返事を待っています")

            return waitReply(app, before, text, timeoutMs)
        } finally {
            if (goHome) {
                delay(300)
                if (root(app) != null) performGlobalAction(GLOBAL_ACTION_HOME)
            }
        }
    }

    private suspend fun waitReply(app: AgentApp, before: List<String>, prompt: String, timeoutMs: Long): AutomationResult {
        val start = System.currentTimeMillis()
        var last = ""
        var stableCount = 0
        var sawActivity = false
        while (System.currentTimeMillis() - start < timeoutMs) {
            delay(700)
            val r = root(app) ?: continue
            val generating = hasStop(r)
            if (generating) sawActivity = true
            val reply = extractReply(collectTexts(r), before, prompt)
            if (reply.isNotEmpty()) sawActivity = true
            if (!generating && reply.isNotEmpty() && reply == last) {
                stableCount++
                // 停止ボタンがなく、約2秒文字が変わらなければ書き終わったとみなす
                if (stableCount >= 3) return AutomationResult.Reply(reply, complete = true)
            } else {
                stableCount = 0
            }
            last = reply
            if (!sawActivity && System.currentTimeMillis() - start > 20_000) break
        }
        return if (last.isNotEmpty()) AutomationResult.Reply(last, complete = false)
        else AutomationResult.Failed("送信操作後に返事を読み取れませんでした", attempted = true)
    }

    /**
     * 今いちばん前にある画面の部品の並びを文字にする（診断用。端末の中にだけ保存する）。
     * 公式アプリの画面が変わって自動操作が効かなくなったとき、どこを直すかを見るため。
     */
    fun dumpActiveWindow(): String {
        val root = rootInActiveWindow ?: return "前面の画面を読めませんでした"
        val sb = StringBuilder("package: ${root.packageName}\n")
        val rect = android.graphics.Rect()
        fun visit(n: AccessibilityNodeInfo, depth: Int) {
            n.getBoundsInScreen(rect)
            sb.append("  ".repeat(depth))
                .append(n.className?.toString()?.substringAfterLast('.') ?: "?")
            n.viewIdResourceName?.let { sb.append(" id=").append(it) }
            n.text?.let { sb.append(" text=\"").append(it.toString().take(80).replace("\n", " ")).append('"') }
            n.contentDescription?.let { sb.append(" desc=\"").append(it.toString().take(80)).append('"') }
            if (n.isClickable) sb.append(" [押せる]")
            if (n.isEditable) sb.append(" [入力欄]")
            if (!n.isVisibleToUser) sb.append(" [見えない]")
            sb.append(" ").append(rect.toShortString()).append('\n')
            for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1) }
        }
        visit(root, 0)
        return sb.toString()
    }

    private fun root(app: AgentApp): AccessibilityNodeInfo? {
        if (!canOperate()) return null
        return rootInActiveWindow?.takeIf { it.packageName == app.packageName }
    }

    private suspend fun <T> waitFor(ms: Long, block: () -> T?): T? {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            block()?.let { return it }
            delay(250)
        }
        return null
    }

    private fun walk(node: AccessibilityNodeInfo?, visit: (AccessibilityNodeInfo) -> Unit) {
        if (node == null) return
        visit(node)
        for (i in 0 until node.childCount) walk(node.getChild(i), visit)
    }

    /** 一番下にある、見えている入力欄。 */
    private fun findInput(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestTop = -1
        val rect = Rect()
        walk(root) { n ->
            if (!n.isPassword && n.isEditable && n.isVisibleToUser && n.isEnabled) {
                n.getBoundsInScreen(rect)
                if (rect.top > bestTop) { bestTop = rect.top; best = n }
            }
        }
        return best
    }

    private fun label(n: AccessibilityNodeInfo): String = listOfNotNull(
        n.contentDescription?.toString(),
        n.text?.toString()?.takeIf { !n.isEditable },
        n.tooltipText?.toString(),
        n.viewIdResourceName?.substringAfterLast('/'),
    ).joinToString(" ")

    /** 入力欄の近くにある送信ボタン。 */
    private fun findSend(root: AccessibilityNodeInfo, input: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val inRect = Rect().also { input?.getBoundsInScreen(it) }
        var best: AccessibilityNodeInfo? = null
        var bestDist = Int.MAX_VALUE
        val r = Rect()
        walk(root) { n ->
            if (!n.isVisibleToUser || !n.isEnabled) return@walk
            val l = label(n)
            if (l.isBlank() || !AgentApps.SEND.containsMatchIn(l)) return@walk
            val clickable = if (n.isClickable) n else clickableParent(n) ?: return@walk
            clickable.getBoundsInScreen(r)
            val d = if (input == null) 0 else kotlin.math.abs(r.centerY() - inRect.centerY()) + kotlin.math.abs(r.left - inRect.right)
            if (d < bestDist) { bestDist = d; best = clickable }
        }
        return best
    }

    private fun clickableParent(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var p = n.parent
        var depth = 0
        while (p != null && depth < 4) {
            if (p.isClickable) return p
            p = p.parent; depth++
        }
        return null
    }

    private fun hasStop(root: AccessibilityNodeInfo): Boolean {
        var found = false
        walk(root) { n ->
            if (!found && n.isVisibleToUser) {
                val d = n.contentDescription?.toString().orEmpty()
                if (d.isNotEmpty() && AgentApps.STOP.containsMatchIn(d)) found = true
            }
        }
        return found
    }

    /** 画面の文字を上から順に集める（入力欄とボタンは除く）。 */
    private fun collectTexts(root: AccessibilityNodeInfo?): List<String> {
        val out = mutableListOf<String>()
        walk(root) { n ->
            if (n.isEditable || !n.isVisibleToUser || n.isPassword) return@walk
            val cls = n.className?.toString().orEmpty()
            if (cls.endsWith("Button")) return@walk
            val t = n.text?.toString()?.trim().orEmpty()
            if (t.isNotEmpty()) out += t
        }
        return out
    }

    private fun extractReply(after: List<String>, before: List<String>, prompt: String): String {
        val remaining = before.groupingBy { it }.eachCount().toMutableMap()
        val p = prompt.trim()
        val fresh = mutableListOf<String>()
        for (t in after) {
            val c = remaining[t] ?: 0
            if (c > 0) { remaining[t] = c - 1; continue }
            if (t == p || (t.length > 8 && p.contains(t))) continue
            if (AgentApps.CHROME.matches(t)) continue
            fresh += t
        }
        // 送った文章より後ろだけを返事とする（上に残っている古い会話を混ぜない）
        val idx = after.indexOfLast { it == p }
        val tail = if (idx >= 0) after.drop(idx + 1).filter { it in fresh } else fresh
        return tail.distinct().joinToString("\n").trim()
    }

    companion object {
        @Volatile var instance: AppAutomationService? = null
            private set
        private val lock = Mutex()

        fun log(msg: String) = Log.i("AppAutomation", msg)
    }
}
