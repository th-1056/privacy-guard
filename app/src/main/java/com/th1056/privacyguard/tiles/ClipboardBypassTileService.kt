package com.th1056.privacyguard.tiles

import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.th1056.privacyguard.data.RootBridge
import java.util.concurrent.Executors

/**
 * 控制中心快捷磁贴：剪贴板免问 5 分钟（写入 Settings.Global 时间戳，零后台定时唤醒）。
 */
class ClipboardBypassTileService : TileService() {

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        io.execute {
            val now = System.currentTimeMillis()
            val cur = RootBridge.getBypassUntilMs(applicationContext)
            val newUntil = if (cur > now) 0L else now + 5 * 60_000L
            val (ok, _) = RootBridge.setBypassUntilMs(newUntil)
            main.post {
                if (ok) {
                    val msg = if (newUntil > 0L) "已开启剪贴板免问 5 分钟" else "已恢复剪贴板读前询问"
                    Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(applicationContext, "Root 授权未就绪", Toast.LENGTH_SHORT).show()
                }
                refreshTileState()
            }
        }
    }

    private fun refreshTileState() {
        val now = System.currentTimeMillis()
        val until = RootBridge.getBypassUntilMs(applicationContext)
        val active = until > now
        qsTile?.apply {
            state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            subtitle = if (active) {
                val mins = ((until - now) / 60_000L).coerceAtLeast(1L)
                "剩余约 ${mins} 分钟"
            } else {
                "询问已开启"
            }
            updateTile()
        }
    }
}
