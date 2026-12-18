package com.example.mycompose.mouse.ui

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.TileServiceCompat
import com.example.mycompose.mouse.R
import com.example.mycompose.mouse.capture.LiveSessionService
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch

/**
 * Quick Settings tile mirroring Joyride v0.1.22 behavior:
 * - Shows Active while a live session is running; tapping stops sharing immediately.
 * - Shows Inactive when idle; tapping launches MainActivity to start a session.
 */
class StartTile : TileService() {
    private val scope = MainScope()

    override fun onStartListening() {
        super.onStartListening()
        scope.launch {
            LiveSessionService.sessionStatus.collect { status ->
                updateTileState(status != LiveSessionService.Status.IDLE)
            }
        }
    }

    override fun onStopListening() {
        scope.coroutineContext.cancelChildren()
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        val active = LiveSessionService.activeInstance
        when {
            active != null -> active.endSession()
            qsTile?.state == Tile.STATE_ACTIVE -> updateTileState(false)
            isLocked -> unlockAndRun { launchSession() }
            else -> launchSession()
        }
    }

    private fun launchSession() {
        TileServiceCompat.startActivityAndCollapse(this, StartWidget.startAction(this))
    }

    private fun updateTileState(active: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = getString(if (active) R.string.tile_active else R.string.tile_inactive)
        tile.updateTile()
    }
}
