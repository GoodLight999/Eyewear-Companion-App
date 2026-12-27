package io.github.goodlight999.eyewear.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.ui.AssistActivity

/** クイック設定のタイルからエージェントを呼ぶ。 */
class AgentTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (Settings(this@AgentTileService).agentEnabled) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
            updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        if (!Settings(this).agentEnabled) return
        val intent = Intent(this, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            startActivityAndCollapse(pi)
        } else {
            // Android 13 以前は Intent 版しかない（14 以降は上の PendingIntent 版を使う）
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
