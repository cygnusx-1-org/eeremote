package org.cygnusx1.eeremote.controls

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.cygnusx1.eeremote.RemoteApplication
import org.cygnusx1.eeremote.remote.Controls
import org.cygnusx1.eeremote.remote.Link
import org.cygnusx1.eeremote.remote.RemoteState
import org.cygnusx1.eeremote.remote.Voice

/**
 * Keeps the TV connected without the app on the screen, for the keys in the [ControlsNotification].
 *
 * With the screen off nobody presses them, and the TV's pings would wake the phone every five seconds. So the connection ends
 * then, and comes back when the screen goes on. When it doesn't come back for a while, like away from home, the controls go
 * away. So they do when the user closes the app. They return the next time the app connects.
 */
class ControlsService : Service() {
    private val app get() = application as RemoteApplication
    private val notification by lazy { ControlsNotification(this) }
    private val screenOn = MutableStateFlow(true)
    private var lastStart = 0

    /** Null while there are no controls. */
    private var scope: CoroutineScope? = null

    /** The TV as it was when it was last connected. */
    private var tv = RemoteState()

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onScreen(on = intent.action == Intent.ACTION_SCREEN_ON)
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val action = intent?.action
        if (action == ACTION_OPEN) {
            open()
        } else if (action == ACTION_PRESS && scope != null) {
            val key = ControlKey.entries.find { it.keyCode == intent.getIntExtra(EXTRA_KEY_CODE, 0) }
            if (key != null) app.controller.press(key.keyCode, key.feature)
        } else {
            close()
        }
        return START_NOT_STICKY
    }

    /** The user closed the app, by swiping it out of the recent ones. Leaving it with Home or Back doesn't get here. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        close()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        letGo()
        super.onDestroy()
    }

    private fun open() {
        app.controller.state.value.let { if (it.connected) tv = it }
        // The system wants this for every start, also when the notification is there already
        ServiceCompat.startForeground(
            this, NOTIFICATION, notification.build(tv, trouble = null),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
        )
        if (scope != null) return
        val scope = MainScope()
        this.scope = scope
        val screenChanges = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
        ContextCompat.registerReceiver(this, screenReceiver, screenChanges, ContextCompat.RECEIVER_NOT_EXPORTED)
        onScreen(getSystemService(PowerManager::class.java).isInteractive)
        scope.launch { showChanges() }
        scope.launch { giveUpInTime() }
    }

    private fun close() {
        letGo()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // Not if the app has started it again meanwhile
        stopSelf(lastStart)
    }

    private fun letGo() {
        val scope = scope ?: return
        this.scope = null
        scope.cancel()
        unregisterReceiver(screenReceiver)
        app.controller.onControlsHidden(Controls.Notification)
    }

    private fun onScreen(on: Boolean) {
        screenOn.value = on
        when {
            !on -> app.controller.onControlsHidden(Controls.Notification)
            // Switched off in the phone's settings meanwhile
            !ControlsNotification.isAllowed(this) -> close()
            else -> app.controller.onControlsShown(Controls.Notification)
        }
    }

    private suspend fun showChanges() {
        // What the notification doesn't show may change many times a second
        val changes = app.controller.state.map { it.copy(field = null, typing = false, voice = Voice.Off) }.distinctUntilChanged()
        changes.collectLatest { state ->
            val link = state.link
            when {
                link == Link.On -> {
                    // The TV tells the rest right after it's connected
                    delay(SETTLES_WITHIN)
                    tv = state
                    show(trouble = null)
                }
                // With a last TV it's only because the screen is off, and stays as it is. Without, the user left the TV.
                link is Link.Off -> if (app.store.lastTv == null) close()
                else -> {
                    // Connecting takes a moment each time the screen goes on, which isn't worth a flicker
                    delay(CONNECTS_WITHIN)
                    tv = tv.copy(tv = state.tv)
                    show(troubleWith(link))
                }
            }
        }
    }

    /** Only the time with the screen on counts, all of it together: away from home it may never be on for long. */
    private suspend fun giveUpInTime() {
        var seconds = 0
        val waiting = combine(screenOn, app.controller.state) { on, state ->
            if (state.connected) Waiting.No else if (on) Waiting.Yes else Waiting.Paused
        }
        waiting.distinctUntilChanged().collectLatest {
            if (it == Waiting.No) seconds = 0
            if (it != Waiting.Yes) return@collectLatest
            while (seconds < GIVES_UP_AFTER) {
                delay(1_000)
                seconds++
            }
            close()
        }
    }

    private enum class Waiting { No, Yes, Paused }

    private fun show(trouble: String?) = getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification.build(tv, trouble))

    companion object {
        private const val ACTION_OPEN = "open"
        private const val ACTION_PRESS = "press"
        private const val ACTION_CLOSE = "close"
        private const val EXTRA_KEY_CODE = "key_code"
        private const val NOTIFICATION = 1

        /** In seconds */
        private const val GIVES_UP_AFTER = 60

        /** Shows the controls of the connected TV. Only while the app is on the screen. */
        fun start(context: Context) = ContextCompat.startForegroundService(context, intent(context, ACTION_OPEN))

        /** Only while the app is on the screen. */
        fun close(context: Context) {
            // Not stopService(), which the system takes badly right after a start
            context.startService(closing(context))
        }

        internal fun closing(context: Context) = intent(context, ACTION_CLOSE)

        internal fun pressing(context: Context, key: ControlKey) = intent(context, ACTION_PRESS).putExtra(EXTRA_KEY_CODE, key.keyCode)

        private fun intent(context: Context, action: String) = Intent(context, ControlsService::class.java).setAction(action)
    }
}
