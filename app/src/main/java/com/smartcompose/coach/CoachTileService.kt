package com.smartcompose.coach

import android.content.Intent
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class CoachTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (CoachForegroundService.isRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (CoachForegroundService.isRunning) {
            val stop = Intent(this, CoachForegroundService::class.java).apply {
                action = CoachForegroundService.ACTION_STOP
            }
            startService(stop)
            qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
        } else {
            if (!Settings.canDrawOverlays(this)) {
                val main = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(main)
                return
            }
            val start = Intent(this, CoachForegroundService::class.java).apply {
                action = CoachForegroundService.ACTION_START_EXPRESS
            }
            startForegroundService(start)
            qsTile?.apply { state = Tile.STATE_ACTIVE; updateTile() }
        }
    }
}
