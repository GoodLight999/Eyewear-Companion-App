package io.github.goodlight999.eyewear.ui

import android.app.Activity
import android.os.Build
import android.os.Bundle
import io.github.goodlight999.eyewear.service.CompanionService

/**
 * メガネのダブルタップ（音声アシスタント）・Bluetooth の音声コマンド・アシスト操作の入口。
 * 透明な画面で一瞬だけ前面に出て、常駐サービスに「聞き取り開始」を伝えて閉じる。
 * 前面にいるあいだに頼むので、裏からでもマイクを使い始められる。
 */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CompanionService.send(this, CompanionService.ACTION_AGENT)
        finish()
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
