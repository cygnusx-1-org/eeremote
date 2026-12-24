package org.cygnusx1.eeremote.controls

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.annotation.IdRes
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import org.cygnusx1.eeremote.MainActivity
import org.cygnusx1.eeremote.R
import org.cygnusx1.eeremote.protocol.Feature
import org.cygnusx1.eeremote.remote.Link
import org.cygnusx1.eeremote.remote.RemoteState
import org.cygnusx1.eeremote.ui.DISABLED_ALPHA
import org.cygnusx1.eeremote.ui.text

/** How long the TV takes to tell the rest once it's connected, in milliseconds. */
internal const val SETTLES_WITHIN = 150L

/** How long it takes to connect at home, in milliseconds. Only after that there's trouble to be shown. */
internal const val CONNECTS_WITHIN = 1_000L

/** Why there's no connection, as the app says it. */
internal fun Context.troubleWith(link: Link): String {
    val failure = (link as? Link.Connecting)?.failure
    return getString(R.string.connecting) + failure?.let { " " + getString(it.reason.text, it.host) }.orEmpty()
}

/** @param folded whether it's also in the notification as long as that isn't opened out */
enum class ControlKey(@param:IdRes val view: Int, val keyCode: Int, val feature: Int, val folded: Boolean = false) {
    PlayPause(R.id.control_play_pause, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, Feature.KEYS, folded = true),
    Mute(R.id.control_mute, KeyEvent.KEYCODE_VOLUME_MUTE, Feature.VOLUME, folded = true),
    VolumeDown(R.id.control_volume_down, KeyEvent.KEYCODE_VOLUME_DOWN, Feature.VOLUME, folded = true),
    VolumeUp(R.id.control_volume_up, KeyEvent.KEYCODE_VOLUME_UP, Feature.VOLUME, folded = true),
    Up(R.id.control_up, KeyEvent.KEYCODE_DPAD_UP, Feature.KEYS),
    Down(R.id.control_down, KeyEvent.KEYCODE_DPAD_DOWN, Feature.KEYS),
    Left(R.id.control_left, KeyEvent.KEYCODE_DPAD_LEFT, Feature.KEYS),
    Right(R.id.control_right, KeyEvent.KEYCODE_DPAD_RIGHT, Feature.KEYS),
    Select(R.id.control_select, KeyEvent.KEYCODE_DPAD_CENTER, Feature.KEYS),
    Power(R.id.control_power, KeyEvent.KEYCODE_POWER, Feature.KEYS),
    Home(R.id.control_home, KeyEvent.KEYCODE_HOME, Feature.KEYS),
    Back(R.id.control_back, KeyEvent.KEYCODE_BACK, Feature.KEYS),
}

/** The notification with the remote's keys. It's on the lock screen too, where they work without unlocking the phone. */
class ControlsNotification(private val context: Context) {
    init {
        // Not a less important one: some phones leave those out on the lock screen. It makes no sound anyway.
        val channel = NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName(context.getString(R.string.controls_channel))
            .setDescription(context.getString(R.string.controls_channel_description))
            .setSound(null, null)
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    /**
     * @param tv as it was when it was last connected, for the keys it has and which of them are lit
     * @param trouble why it isn't connected, or null when it is
     */
    fun build(tv: RemoteState, trouble: String?): Notification {
        val name = tv.tv?.name.orEmpty()
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_tv)
            .setColor(ContextCompat.getColor(context, R.color.control_accent))
            .setContentTitle(name)
            .setSubText(if (trouble == null) name else context.getString(R.string.controls_trouble, name, trouble))
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(keys(R.layout.controls_folded, ControlKey.entries.filter { it.folded }, tv, trouble))
            .setCustomBigContentView(keys(R.layout.controls, ControlKey.entries, tv, trouble))
            .setContentIntent(openApp())
            // Since Android 14 it can be swiped away
            .setDeleteIntent(PendingIntent.getService(context, 0, ControlsService.closing(context), PendingIntent.FLAG_IMMUTABLE))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setLocalOnly(true)
            .build()
    }

    private fun keys(layout: Int, keys: List<ControlKey>, tv: RemoteState, trouble: String?) = RemoteViews(context.packageName, layout).apply {
        for (key in keys) {
            val press = ControlsService.pressing(context, key)
            setOnClickPendingIntent(key.view, PendingIntent.getService(context, key.keyCode, press, PendingIntent.FLAG_IMMUTABLE))
            val usable = trouble == null && tv.features and key.feature != 0
            setInt(key.view, "setImageAlpha", if (usable) 255 else (255 * DISABLED_ALPHA).roundToInt())
            val lit = key == ControlKey.Mute && tv.muted || key == ControlKey.Power && tv.screenOn && trouble == null
            if (key == ControlKey.Mute || key == ControlKey.Power) {
                setInt(key.view, "setBackgroundResource", if (lit) R.drawable.control_lit else R.drawable.control)
            }
        }
    }

    private fun openApp(): PendingIntent {
        val app = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(context, 0, app, PendingIntent.FLAG_IMMUTABLE)
    }

    companion object {
        private const val CHANNEL = "controls"

        /** Whether the phone would show it: the user can switch off the app's notifications, or only this one. */
        fun isAllowed(context: Context): Boolean {
            val manager = NotificationManagerCompat.from(context)
            return manager.areNotificationsEnabled() &&
                manager.getNotificationChannelCompat(CHANNEL)?.importance != NotificationManagerCompat.IMPORTANCE_NONE
        }
    }
}
