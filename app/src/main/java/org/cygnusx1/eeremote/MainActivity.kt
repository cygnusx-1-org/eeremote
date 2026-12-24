package org.cygnusx1.eeremote

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.cygnusx1.eeremote.protocol.Feature
import org.cygnusx1.eeremote.protocol.KeyAction
import org.cygnusx1.eeremote.ui.RemoteTheme
import org.cygnusx1.eeremote.ui.RemoteUi

class MainActivity : ComponentActivity() {
    private val app get() = application as RemoteApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            RemoteTheme {
                RemoteUi(app.controller, app.store, app.networks)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app.controller.onShown()
    }

    override fun onStop() {
        super.onStop()
        app.controller.onHidden()
    }

    /** The TV repeats a held key itself, so only the first "down" goes there. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!isForTv(keyCode)) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) app.controller.key(keyCode, KeyAction.Down)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!isForTv(keyCode)) return super.onKeyUp(keyCode, event)
        app.controller.key(keyCode, KeyAction.Up)
        return true
    }

    /** The phone's volume keys are the TV's while it's connected, and the phone's own otherwise. */
    private fun isForTv(keyCode: Int) = app.controller.state.value.can(Feature.VOLUME) &&
        (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_MUTE)
}
