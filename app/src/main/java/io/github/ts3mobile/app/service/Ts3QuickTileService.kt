package io.github.ts3mobile.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.ts3mobile.app.MainActivity
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.settings.wrapAppLocaleContext

class Ts3QuickTileService : TileService() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapAppLocaleContext(newBase))
    }

    override fun onStartListening() {
        super.onStartListening()
        renderTile()
    }

    override fun onClick() {
        super.onClick()
        val bridge = (applicationContext as? Ts3MobileApplication)?.quickTile
        val snapshot = bridge?.snapshot?.value ?: QuickTileSnapshot()
        when (QuickTilePolicy.resolveClick(snapshot)) {
            QuickTileClickAction.TOGGLE_MUTE -> {
                if (bridge?.requestMuteToggle() != true) {
                    openMainApp()
                } else {
                    renderTile()
                }
            }
            QuickTileClickAction.OPEN_APP, QuickTileClickAction.OPEN_APP_FOR_SAFETY_MUTE -> openMainApp()
        }
    }

    private fun renderTile() {
        val tile = qsTile ?: return
        val strings = wrapAppLocaleContext(this)
        val snapshot = (applicationContext as? Ts3MobileApplication)?.quickTile?.snapshot?.value ?: QuickTileSnapshot()
        tile.label = strings.getString(R.string.quick_tile_label)
        tile.state =
            if (snapshot.connected && !snapshot.playbackMuted && !snapshot.safetyMuted) {
                Tile.STATE_ACTIVE
            } else {
                Tile.STATE_INACTIVE
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle =
                when {
                    !snapshot.connected -> strings.getString(R.string.quick_tile_disconnected)
                    snapshot.safetyMuted -> strings.getString(R.string.quick_tile_safety_muted)
                    snapshot.playbackMuted -> strings.getString(R.string.quick_tile_muted)
                    !snapshot.channelName.isNullOrBlank() -> snapshot.channelName
                    else -> strings.getString(R.string.quick_tile_listening)
                }
        }
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openMainApp() {
        val intent =
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending =
                PendingIntent.getActivity(
                    this,
                    REQUEST_OPEN_APP,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private companion object {
        const val REQUEST_OPEN_APP = 4101
    }
}
