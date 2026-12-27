package io.github.goodlight999.eyewear.ui

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import io.github.goodlight999.eyewear.AppState
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.bt.HeadsetLink
import io.github.goodlight999.eyewear.service.CompanionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * メガネのダブルタップ（音声アシスタント）・Bluetooth の音声コマンド・アシスト操作の入口。
 * 透明な画面で一瞬だけ前面に出て、常駐サービスに「聞き取り開始」を伝えて閉じる。
 * 前面にいるあいだに頼むので、裏からでもマイクを使い始められる。
 * 設定でオンなら、ロック画面の上でも開く（オフだと解除するまで届かない）。
 */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val settings = Settings(this)
        if (settings.agentEnabled && settings.showWhenLocked) setShowWhenLocked(true)
        super.onCreate(savedInstanceState)
        val action = intent?.action
        val fromHeadset = action == Intent.ACTION_VOICE_COMMAND
        if (AppState.inputTest.value) {
            AppState.recordInput("音声アシスタントの呼び出し", action ?: "（種類なし）")
            if (fromHeadset) {
                // 応えないと Android は5秒間つぎの呼び出しを受け付けないので、入力テストでは応えておく
                val link = HeadsetLink(applicationContext)
                testScope.launch {
                    val ok = link.acknowledge(settings.glassesAddress)
                    AppState.add("入力", if (ok) "メガネに応えました" else "メガネに応えられませんでした（つながっていないか、権限がありません）")
                    link.release()
                }
            }
        } else if (settings.agentEnabled) {
            CompanionService.send(this, CompanionService.ACTION_AGENT, fromHeadset = fromHeadset)
        }
        finish()
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    }
}
