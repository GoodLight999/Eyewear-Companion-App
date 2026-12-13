package io.github.goodlight999.eyewear

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class EyewearApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "常駐（翻訳・エージェント）", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_HANDOFF, "公式アプリへの受け渡し", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    companion object {
        const val CH_SERVICE = "service"
        const val CH_HANDOFF = "handoff"
    }
}
