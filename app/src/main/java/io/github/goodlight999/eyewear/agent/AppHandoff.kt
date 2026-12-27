package io.github.goodlight999.eyewear.agent

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.core.app.NotificationCompat
import io.github.goodlight999.eyewear.EyewearApp
import io.github.goodlight999.eyewear.R
import io.github.goodlight999.eyewear.core.AgentTarget

/**
 * 公式アプリに文章を渡すだけの経路（送信は本人がタップ）。
 * 裏から画面を開けないときは通知を出し、タップで開く。
 */
object AppHandoff {
    fun intentFor(context: Context, target: AgentTarget, text: String): Intent {
        val pkg = AgentApps.of(target).packageName
        val q = Uri.encode(text)
        return when (target) {
            AgentTarget.CHATGPT -> Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/?q=$q")).setPackage(pkg)
            AgentTarget.CLAUDE -> Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai/new?q=$q")).setPackage(pkg)
            else -> Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).setPackage(pkg)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private const val NOTIFICATION_BASE = 2000

    fun clearNotifications(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        AgentTarget.entries.forEach { nm.cancel(NOTIFICATION_BASE + it.ordinal) }
    }

    enum class Result { OPENED, NOTIFIED, MISSING, BLOCKED }
    fun handoff(context: Context, target: AgentTarget, text: String): Result {
        // 念のためクリップボードにも置く（貼り付けで使える）
        runCatching {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Eyewear Companion", text))
        }
        val intent = intentFor(context, target, text)
        val canLaunch = intent.resolveActivity(context.packageManager) != null
        val fallback = context.packageManager.getLaunchIntentForPackage(AgentApps.of(target).packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val toLaunch = if (canLaunch) intent else fallback ?: return Result.MISSING

        if (!context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked && AndroidSettings.canDrawOverlays(context)) {
            if (runCatching { context.startActivity(toLaunch) }.isSuccess) return Result.OPENED
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled() ||
            nm.getNotificationChannel(EyewearApp.CH_HANDOFF)?.importance == NotificationManager.IMPORTANCE_NONE
        ) return Result.BLOCKED
        val pi = PendingIntent.getActivity(
            context, target.ordinal, toLaunch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, EyewearApp.CH_HANDOFF)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("${target.label}に送る文章ができました")
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        nm.notify(NOTIFICATION_BASE + target.ordinal, n)
        return Result.NOTIFIED
    }
}
