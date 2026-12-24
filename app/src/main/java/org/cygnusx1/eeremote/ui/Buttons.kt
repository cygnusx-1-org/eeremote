package org.cygnusx1.eeremote.ui

import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.cygnusx1.eeremote.protocol.KeyAction

const val DISABLED_ALPHA = 0.35f

fun isVolumeKey(keyCode: Int) =
    keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_MUTE

fun View.tick() {
    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
}

/** A key that is held for as long as the finger stays on it. The TV makes the repeats and the long presses of it. */
@Composable
fun KeyButton(
    @DrawableRes icon: Int, label: String, enabled: Boolean, onAction: (KeyAction) -> Unit, modifier: Modifier = Modifier, highlighted: Boolean = false,
    iconSize: Dp = 24.dp,
) {
    val view = LocalView.current
    val action by rememberUpdatedState(onAction)
    var pressed by remember { mutableStateOf(false) }
    val key = Modifier
        .semantics(mergeDescendants = true) { describeKey(label, enabled) { action(KeyAction.Press) } }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                awaitFirstDown()
                view.tick()
                pressed = true
                action(KeyAction.Down)
                try {
                    waitForUpOrCancellation()
                } finally {
                    action(KeyAction.Up)
                    pressed = false
                }
            }
        }
    ButtonSurface(modifier, key, enabled, highlighted, pressed) { Icon(painterResource(icon), contentDescription = null, Modifier.size(iconSize)) }
}

/** A button that does one thing when tapped. */
@Composable
fun TapButton(
    label: String, enabled: Boolean, onTap: () -> Unit, modifier: Modifier = Modifier, highlighted: Boolean = false, content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val tap = Modifier
        .clickable(enabled, role = Role.Button) {
            view.tick()
            onTap()
        }
        .semantics(mergeDescendants = true) { contentDescription = label }
    ButtonSurface(modifier, tap, enabled, highlighted, pressed = false, content)
}

@Composable
private fun ButtonSurface(
    modifier: Modifier, input: Modifier, enabled: Boolean, highlighted: Boolean, pressed: Boolean, content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.alpha(if (enabled) 1f else DISABLED_ALPHA), shape = CircleShape,
        color = if (pressed) colors.primary else if (highlighted) colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor = if (pressed) colors.onPrimary else if (highlighted) colors.onPrimaryContainer else colors.onSurface,
    ) {
        Box(Modifier.fillMaxSize().clip(CircleShape).then(input), contentAlignment = Alignment.Center) { content() }
    }
}

/** For screen readers, whose double tap presses the key once. */
fun SemanticsPropertyReceiver.describeKey(label: String, enabled: Boolean, press: () -> Unit) {
    contentDescription = label
    role = Role.Button
    if (enabled) {
        onClick {
            press()
            true
        }
    } else {
        disabled()
    }
}

/** How loud the voice is, while it's recorded. */
@Composable
fun LevelBars(level: Float) {
    val shown by animateFloatAsState(level, label = "level")
    Row(Modifier.height(28.dp), Arrangement.spacedBy(3.dp), Alignment.CenterVertically) {
        for (share in BAR_SHARES) {
            Box(Modifier.width(4.dp).height((4 + 24 * shown * share).dp).background(LocalContentColor.current, RoundedCornerShape(2.dp)))
        }
    }
}

private val BAR_SHARES = floatArrayOf(0.45f, 0.8f, 1f, 0.7f, 0.4f)
