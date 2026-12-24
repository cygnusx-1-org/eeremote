package org.cygnusx1.eeremote.controls

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.cygnusx1.eeremote.R
import org.cygnusx1.eeremote.RemoteApplication
import org.cygnusx1.eeremote.remote.Controls
import org.cygnusx1.eeremote.remote.Failure
import org.cygnusx1.eeremote.remote.Link

/**
 * The TV's power key in the phone's quick settings. It's lit while the TV is on, as the key in the app is.
 *
 * It needs neither the app nor the notification: the TV is connected while the quick settings are open. Without either of
 * them, though, the app is in the background for Android, which leaves it the network for some seconds only, and again for
 * some seconds after a tap.
 */
class PowerTile : TileService() {
    private val app get() = application as RemoteApplication

    /** Null while the quick settings are closed. */
    private var scope: CoroutineScope? = null
    private var saysNoWifi = false

    override fun onStartListening() {
        super.onStartListening()
        if (scope != null) return
        val scope = MainScope()
        this.scope = scope
        app.controller.onControlsShown(Controls.Tile)
        scope.launch { showChanges() }
    }

    override fun onStopListening() {
        letGo()
        super.onStopListening()
    }

    override fun onDestroy() {
        letGo()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        app.controller.press(ControlKey.Power.keyCode, ControlKey.Power.feature)
    }

    private fun letGo() {
        val scope = scope ?: return
        this.scope = null
        scope.cancel()
        app.controller.onControlsHidden(Controls.Tile)
    }

    private suspend fun showChanges() {
        val changes = app.controller.state.map { Triple(it.link, it.screenOn, it.tv?.name.orEmpty()) }.distinctUntilChanged()
        changes.collectLatest { (link, screenOn, name) ->
            when {
                link == Link.On -> {
                    // The TV tells the rest right after it's connected
                    delay(SETTLES_WITHIN)
                    show(if (screenOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE, name)
                }
                link is Link.Off -> show(Tile.STATE_UNAVAILABLE, getString(R.string.tile_no_tv))
                else -> {
                    // Connecting takes a moment each time the quick settings open, which isn't worth a flicker
                    delay(CONNECTS_WITHIN)
                    if (!app.networks.isKeptOff()) {
                        show(Tile.STATE_INACTIVE, troubleWith(link))
                        saysNoWifi = (link as? Link.Connecting)?.failure?.reason == Failure.Reason.NotOnWifi
                    } else if (saysNoWifi) {
                        // The phone is on Wi-Fi again, and whether the TV is on will show after a tap
                        show(Tile.STATE_INACTIVE, name)
                    }
                    // Else it's no trouble with the TV. What the tile said last stays, and a tap still gets there.
                }
            }
        }
    }

    private fun show(state: Int, subtitle: String) {
        saysNoWifi = false
        val tile = qsTile ?: return
        tile.state = state
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = subtitle
        tile.updateTile()
    }
}
