package com.maheshgkraj.lockzone

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

class GuestModeTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        val prefs = LockPrefs(this)
        if (!prefs.hasMasterPin()) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivityAndCollapse(intent)
            return
        }

        if (!prefs.isGuestModeActive) {
            prefs.isGuestModeActive = true
            prefs.isProtectionEnabled = true
            LockMonitorService.clearAllUnlocks()
            ContextCompat.startForegroundService(this, Intent(this, LockMonitorService::class.java))
            refreshTileState()
        } else {
            val unlockIntent = Intent(this, LockOverlayActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(LockOverlayActivity.EXTRA_DISABLE_GUEST_MODE, true)
            }
            startActivityAndCollapse(unlockIntent)
        }
    }

    private fun refreshTileState() {
        val tile = qsTile ?: return
        val active = LockPrefs(this).isGuestModeActive
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (active) "Guest Lock ON" else "Guest Lock"
        tile.updateTile()
    }
}
