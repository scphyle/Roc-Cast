package net.tazhome.roccast

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile: tap to cast to the last receiver, tap again to stop. */
class CastTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    private fun render() {
        val tile = qsTile ?: return
        val running = CastService.isRunning
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.launcher_name)
        tile.subtitle = when {
            running -> CastService.currentReceiver ?: "Casting"
            else -> CastControls.quickTargetName(this) ?: "Not set up"
        }
        tile.icon = Icon.createWithResource(
            this, if (running) R.drawable.ic_cast_connected else R.drawable.ic_cast
        )
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        if (CastService.isRunning) {
            startService(CastControls.stopIntent(this))
            return
        }
        unlockAndRun {
            val intent = CastControls.quickStartIntent(this)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
    }
}
