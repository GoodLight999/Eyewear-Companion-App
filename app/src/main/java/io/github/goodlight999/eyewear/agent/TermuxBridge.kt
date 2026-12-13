package io.github.goodlight999.eyewear.agent

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class TermuxResult(val stdout: String, val stderr: String, val exitCode: Int, val error: String?)

/**
 * Termux の RUN_COMMAND で、Termux 内に入れた公式CLI（Claude Code / Codex CLI / Gemini CLI）を動かす。
 * 各CLIは使う人自身のサブスクのアカウントでログインしておく（API キーは使わない）。
 * 実体は termux/eyewear-ask（README の手順で Termux の ~/bin に置く）。
 */
object TermuxBridge {
    private const val TERMUX = "com.termux"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    private val ids = AtomicInteger(1)
    internal val waiting = ConcurrentHashMap<Int, CompletableDeferred<TermuxResult>>()

    fun installed(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(TERMUX, 0); true }.getOrDefault(false)

    fun permitted(context: Context): Boolean =
        context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** agent: claude / chatgpt / gemini */
    suspend fun ask(
        context: Context,
        script: String,
        agent: String,
        prompt: String,
        newConversation: Boolean,
        timeoutMs: Long,
    ): TermuxResult = runCommand(
        context, script, arrayOf(agent, prompt, if (newConversation) "new" else "continue"), timeoutMs,
    )

    /** Termux で任意のコマンドを裏で動かし、結果を待つ（Termux 側で allow-external-apps が必要）。 */
    suspend fun runCommand(context: Context, path: String, args: Array<String>, timeoutMs: Long): TermuxResult {
        val id = ids.getAndIncrement()
        val deferred = CompletableDeferred<TermuxResult>()


        val resultIntent = Intent(context, TermuxResultService::class.java).putExtra(EXTRA_ID, id)
        val pi = PendingIntent.getService(
            context, id, resultIntent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE,
        )
        val intent = Intent()
            .setClassName(TERMUX, "com.termux.app.RunCommandService")
            .setAction("com.termux.RUN_COMMAND")
            .putExtra("com.termux.RUN_COMMAND_PATH", path)
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", args)
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
        waiting[id] = deferred
        try {
            if (context.startService(intent) == null) return TermuxResult("", "", -1, "Termux が見つかりません")
            return withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: TermuxResult("", "", -1, "時間内に返事がありませんでした")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("TermuxBridge", "start failed", e)
            return TermuxResult("", "", -1, "Termux を呼び出せませんでした: ${e.message}")
        } finally {
            waiting.remove(id)
            pi.cancel()
        }
    }

    const val BASH = "/data/data/com.termux/files/usr/bin/bash"

    const val EXTRA_ID = "eyewear_termux_id"
}

/** Termux が実行結果を PendingIntent で返してくる先。 */
class TermuxResultService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getIntExtra(TermuxBridge.EXTRA_ID, -1) ?: -1
        val b = intent?.getBundleExtra("result")
        val res = TermuxResult(
            stdout = b?.getString("stdout").orEmpty(),
            stderr = b?.getString("stderr").orEmpty(),
            exitCode = b?.getInt("exitCode", -1) ?: -1,
            error = b?.getString("errmsg")?.takeIf { (b.getInt("err", -1)) > 0 && it.isNotBlank() },
        )
        TermuxBridge.waiting.remove(id)?.complete(res)
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
