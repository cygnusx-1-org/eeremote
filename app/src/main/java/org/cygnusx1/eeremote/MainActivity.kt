package org.cygnusx1.eeremote

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.cygnusx1.eeremote.controls.ControlsNotification
import org.cygnusx1.eeremote.controls.ControlsService
import org.cygnusx1.eeremote.protocol.Feature
import org.cygnusx1.eeremote.protocol.KeyAction
import org.cygnusx1.eeremote.ui.RemoteTheme
import org.cygnusx1.eeremote.ui.RemoteUi

class MainActivity : ComponentActivity() {
    private val app get() = application as RemoteApplication
    private var controls by mutableStateOf(false)

    /** The volume keys that went down for the TV. They go up for it too, also when it turned out not to have them meanwhile. */
    private val downForTv = mutableSetOf<Int>()

    /** Asked by the app, on the first connection: a no needs no comment. */
    private val offerNotification = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) switchControls(true)
    }

    /** Asked because the user switched the controls on. */
    private val askForNotification = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) switchControls(true) else tellNotAllowed()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        controls = app.store.controls
        setContent {
            RemoteTheme {
                RemoteUi(app.controller, app.store, app.networks, controls, onControls = ::switchControls)
            }
        }
        lifecycleScope.launch {
            // The system lets the controls start only while the app is on the screen
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.controller.state.map { it.connected }.distinctUntilChanged().collect { if (it) showControls() }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app.controller.onShown()
    }

    override fun onStop() {
        super.onStop()
        // When the phone is turned, nobody tells that they go up, and the TV would repeat them on and on
        for (keyCode in downForTv) app.controller.key(keyCode, KeyAction.Up)
        downForTv.clear()
        app.controller.onHidden()
    }

    private fun showControls() {
        if (!controls) return
        if (ControlsNotification.isAllowed(this)) {
            ControlsService.start(this)
        } else if (isNotificationPermissionMissing()) {
            // Off until the answer is yes, so that this never asks again by itself
            keepControls(false)
            offerNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun switchControls(on: Boolean) {
        if (!on) {
            keepControls(false)
            ControlsService.close(this)
        } else if (ControlsNotification.isAllowed(this)) {
            keepControls(true)
            if (app.controller.state.value.connected) ControlsService.start(this)
        } else if (isNotificationPermissionMissing()) {
            askForNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            tellNotAllowed()
        }
    }

    private fun keepControls(on: Boolean) {
        controls = on
        app.store.controls = on
    }

    private fun isNotificationPermissionMissing() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    private fun tellNotAllowed() = Toast.makeText(this, R.string.controls_denied, Toast.LENGTH_LONG).show()

    /** The TV repeats a held key itself, so only the first "down" goes there. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (event.repeatCount == 0) {
            if (isForTv(keyCode)) {
                downForTv += keyCode
                app.controller.key(keyCode, KeyAction.Down)
            } else {
                downForTv -= keyCode
            }
        }
        return keyCode in downForTv || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!downForTv.remove(keyCode)) return super.onKeyUp(keyCode, event)
        app.controller.key(keyCode, KeyAction.Up)
        return true
    }

    /** The phone's volume keys are the TV's while it's connected, and the phone's own otherwise. */
    private fun isForTv(keyCode: Int) = app.controller.state.value.can(Feature.VOLUME) &&
        (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_MUTE)
}
