package org.cygnusx1.eeremote.ui

import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.cygnusx1.eeremote.R
import org.cygnusx1.eeremote.protocol.KeyAction

/** The part of the ring's radius that is the center key, as on Google's remote. */
private const val CENTER_SHARE = 0.4f

/** Clockwise from the right, as angles go on the screen. */
private val DIRECTIONS = intArrayOf(
    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP,
)

/** The direction of a movement: along its longer side. */
internal fun directionOf(movement: Offset): Int = when {
    abs(movement.x) > abs(movement.y) -> if (movement.x > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
    movement.y > 0 -> KeyEvent.KEYCODE_DPAD_DOWN
    else -> KeyEvent.KEYCODE_DPAD_UP
}

/** The key of the ring at [position], or null in the corners around it. */
internal fun keyAt(position: Offset, size: IntSize): Int? {
    val radius = minOf(size.width, size.height) / 2f
    val fromCenter = position - Offset(size.width / 2f, size.height / 2f)
    val distance = hypot(fromCenter.x, fromCenter.y)
    return when {
        distance > radius -> null
        distance <= radius * CENTER_SHARE -> KeyEvent.KEYCODE_DPAD_CENTER
        else -> directionOf(fromCenter)
    }
}

/** The ring with the four directions and the center key. */
@Composable
fun ArrowPad(enabled: Boolean, onKey: (Int, KeyAction) -> Unit, modifier: Modifier) {
    val view = LocalView.current
    val send by rememberUpdatedState(onKey)
    var pressed by remember { mutableStateOf<Int?>(null) }
    val colors = MaterialTheme.colorScheme
    val input = Modifier.pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val key = keyAt(awaitFirstDown().position, size) ?: return@awaitEachGesture
            view.tick()
            pressed = key
            send(key, KeyAction.Down)
            try {
                waitForUpOrCancellation()
            } finally {
                send(key, KeyAction.Up)
                pressed = null
            }
        }
    }
    Box(modifier.alpha(if (enabled) 1f else DISABLED_ALPHA).then(input)) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = size.minDimension / 2
            drawCircle(colors.surfaceContainer, radius)
            DIRECTIONS.forEachIndexed { index, key ->
                if (pressed == key) drawArc(colors.primaryContainer, startAngle = index * 90f - 45f, sweepAngle = 90f, useCenter = true)
                rotate(index * 90f) {
                    // In the middle of the ring, and as big on every size of it
                    val tip = Offset(center.x + radius * (1 + CENTER_SHARE) / 2 + 9.5.dp.toPx(), center.y)
                    val arm = 13.5.dp.toPx()
                    val arrow = Path().apply {
                        moveTo(tip.x - arm, tip.y - arm)
                        lineTo(tip.x, tip.y)
                        lineTo(tip.x - arm, tip.y + arm)
                    }
                    drawPath(arrow, colors.onSurface, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
            drawCircle(colors.background, radius * CENTER_SHARE)
            drawCircle(
                if (pressed == KeyEvent.KEYCODE_DPAD_CENTER) colors.primaryContainer else colors.surfaceContainerHighest,
                radius * CENTER_SHARE - 2.dp.toPx(),
            )
        }
        // What a screen reader finds: the drawing above has no parts
        ReaderKey(R.string.key_up, KeyEvent.KEYCODE_DPAD_UP, enabled, onKey, Alignment.TopCenter)
        ReaderKey(R.string.key_left, KeyEvent.KEYCODE_DPAD_LEFT, enabled, onKey, AbsoluteAlignment.CenterLeft)
        ReaderKey(R.string.key_select, KeyEvent.KEYCODE_DPAD_CENTER, enabled, onKey, Alignment.Center)
        ReaderKey(R.string.key_right, KeyEvent.KEYCODE_DPAD_RIGHT, enabled, onKey, AbsoluteAlignment.CenterRight)
        ReaderKey(R.string.key_down, KeyEvent.KEYCODE_DPAD_DOWN, enabled, onKey, Alignment.BottomCenter)
    }
}

@Composable
private fun BoxScope.ReaderKey(
    label: Int, key: Int, enabled: Boolean, onKey: (Int, KeyAction) -> Unit, alignment: Alignment,
) {
    val text = stringResource(label)
    Box(Modifier.align(alignment).size(80.dp).semantics { describeKey(text, enabled) { onKey(key, KeyAction.Press) } })
}

/**
 * Swiping moves the TV's focus one step in that direction, and on while the finger stays down: slowly at first, then faster.
 * A tap selects, and holding still is a long press.
 */
@Composable
fun SwipePad(enabled: Boolean, onKey: (Int, KeyAction) -> Unit, modifier: Modifier) {
    val view = LocalView.current
    val send by rememberUpdatedState(onKey)
    var movement by remember { mutableStateOf(Offset.Zero) }
    var width by remember { mutableIntStateOf(0) }
    val moving by remember { derivedStateOf { movement != Offset.Zero } }
    val colors = MaterialTheme.colorScheme
    val label = stringResource(R.string.swipe_pad)
    val input = Modifier.pointerInput(enabled) {
        if (!enabled) return@pointerInput
        coroutineScope {
            awaitEachGesture {
                val finger = awaitFirstDown().id
                try {
                    when (val start = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitStart(finger) }) {
                        null -> {
                            view.tick()
                            send(KeyEvent.KEYCODE_DPAD_CENTER, KeyAction.Down)
                            try {
                                awaitLift(finger) {}
                            } finally {
                                send(KeyEvent.KEYCODE_DPAD_CENTER, KeyAction.Up)
                            }
                        }
                        Start.Lifted -> {
                            view.tick()
                            send(KeyEvent.KEYCODE_DPAD_CENTER, KeyAction.Press)
                        }
                        Start.Cancelled -> Unit
                        is Start.Moved -> {
                            movement = start.by
                            val step = {
                                view.tick()
                                send(directionOf(movement), KeyAction.Press)
                            }
                            // Here and not in the job: the finger of a quick flick is gone before that starts
                            step()
                            val steps = repeatSteps(step)
                            try {
                                awaitLift(finger) { movement += it }
                            } finally {
                                steps.cancel()
                            }
                        }
                    }
                } finally {
                    movement = Offset.Zero
                }
            }
        }
    }
    Box(
        modifier.alpha(if (enabled) 1f else DISABLED_ALPHA).clip(PadShape).background(colors.surfaceContainer).border(1.dp, colors.outlineVariant, PadShape)
            .onSizeChanged { width = it.width }
            .then(input)
            .semantics { describeKey(label, enabled) { onKey(KeyEvent.KEYCODE_DPAD_CENTER, KeyAction.Press) } },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .absoluteOffset {
                    // Follows the finger, also where one reads from right to left, and stays in the pad
                    val room = (width - 80.dp.toPx()).coerceAtLeast(0f) / 2
                    IntOffset(movement.x.coerceIn(-room, room).roundToInt(), movement.y.coerceIn(-room, room).roundToInt())
                }
                .size(56.dp).background(if (moving) colors.primary else colors.surfaceContainerHighest, CircleShape),
        )
        Text(
            stringResource(R.string.swipe_hint), Modifier.align(Alignment.BottomCenter).padding(24.dp), color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private val PadShape = RoundedCornerShape(40.dp)

private sealed interface Start {
    data object Lifted : Start

    /** Android took the touch away, e.g. for one of its own gestures. */
    data object Cancelled : Start
    data class Moved(val by: Offset) : Start
}

/** Until the finger is lifted or has moved for real. A touch that's taken away comes as one lifted and used already. */
private suspend fun AwaitPointerEventScope.awaitStart(finger: PointerId): Start {
    var moved = Offset.Zero
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == finger } ?: return Start.Cancelled
        if (!change.pressed) return if (change.isConsumed) Start.Cancelled else Start.Lifted
        moved += change.positionChange()
        change.consume()
        if (moved.getDistance() > viewConfiguration.touchSlop) return Start.Moved(moved)
    }
}

private suspend fun AwaitPointerEventScope.awaitLift(finger: PointerId, onMoved: (Offset) -> Unit) {
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == finger } ?: return
        if (!change.pressed) return
        onMoved(change.positionChange())
        change.consume()
    }
}

/** The steps after the first, at the pace of Google's remote. */
private fun CoroutineScope.repeatSteps(step: () -> Unit): Job = launch {
    delay(750)
    step()
    delay(500)
    while (true) {
        step()
        delay(250)
    }
}
