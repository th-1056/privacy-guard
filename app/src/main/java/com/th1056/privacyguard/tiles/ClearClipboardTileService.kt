package com.th1056.privacyguard.tiles

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

/**
 * 控制中心快捷磁贴：一键清空剪贴板（零常驻，点击即执行并退出）。
 */
class ClearClipboardTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            subtitle = "点击清空"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching {
            cm?.clearPrimaryClip()
        }.onFailure {
            runCatching { cm?.setPrimaryClip(ClipData.newPlainText("", "")) }
        }
        Toast.makeText(applicationContext, "剪贴板已清空", Toast.LENGTH_SHORT).show()
    }
}
