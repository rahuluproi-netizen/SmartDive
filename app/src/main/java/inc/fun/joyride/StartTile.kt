package inc.`fun`.joyride

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class StartTile : TileService() {
    override fun onStartListening() = showSession()
    override fun onTileAdded() = showSession()

    private fun showSession() {
        val tile = qsTile ?: return
        val active = ClaudeForeground.active != null
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = getString(if (active) R.string.tile_active else R.string.tile_inactive)
        tile.updateTile()
    }

    override fun onClick() {
        when {
            ClaudeForeground.active != null -> {
                ClaudeForeground.stop(this)
                showSession()
            }
            isLocked -> unlockAndRun { launch() }
            else -> launch()
        }
    }

    private fun launch() {
        val intent = Intent(this, MainActivity::class.java)
            .putExtra("autostart", true)
            .putExtra("push_to_talk", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            val pending = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
