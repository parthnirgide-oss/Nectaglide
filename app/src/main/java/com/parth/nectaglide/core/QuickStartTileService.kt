package com.parth.nectaglide.core

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.parth.nectaglide.MainActivity
import com.parth.nectaglide.data.AgentRunState

/**
 * Quick Settings shade tile: tap to launch NectaGlide or Emergency-Stop an active session.
 */
class QuickStartTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val engine = AgentEngine.getInstance(applicationContext)
        if (engine.uiState.value.runState != AgentRunState.IDLE) {
            engine.emergencyStop("Stopped from Quick Settings tile")
            refreshTile()
            return
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                99,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(launchIntent)
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val running = AgentEngine.getInstance(applicationContext).uiState.value.runState != AgentRunState.IDLE
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (running) "Stop NectaGlide" else "NectaGlide"
        tile.updateTile()
    }
}
