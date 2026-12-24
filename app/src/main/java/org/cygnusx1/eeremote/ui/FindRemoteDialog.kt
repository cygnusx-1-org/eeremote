package org.cygnusx1.eeremote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.delay
import org.cygnusx1.eeremote.R

private const val SOUND_SECONDS = 30

/** Keeps its room, and is there for nobody. */
private val Hidden = Modifier.alpha(0f).clearAndSetSemantics {}

/** @param timed whether the sound lasts [SOUND_SECONDS] and can be stopped. Otherwise it's only started. */
@Composable
fun FindRemoteDialog(timed: Boolean, onSound: (start: Boolean) -> Unit, onClose: () -> Unit) {
    var secondsLeft by rememberSaveable { mutableIntStateOf(0) }
    val playing = secondsLeft > 0
    LaunchedEffect(playing) {
        while (secondsLeft > 0) {
            delay(1_000)
            secondsLeft--
        }
    }
    fun stop() {
        if (playing) onSound(false)
        secondsLeft = 0
    }
    AlertDialog(
        onDismissRequest = {
            stop()
            onClose()
        },
        title = { Text(stringResource(R.string.menu_find_remote)) },
        // As wide and high with either text, so the dialog stays the same
        text = {
            Text(
                when {
                    playing -> stringResource(R.string.find_playing, secondsLeft)
                    timed -> stringResource(R.string.find_text)
                    else -> stringResource(R.string.find_text_untimed)
                },
                Modifier.fillMaxWidth(), minLines = 3,
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (playing) {
                        stop()
                    } else {
                        onSound(true)
                        if (timed) secondsLeft = SOUND_SECONDS
                    }
                },
            ) {
                // The room of the longer one, so Cancel stays where it is
                Box(contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.find_start), if (playing) Hidden else Modifier)
                    Text(stringResource(R.string.find_stop), if (playing) Modifier else Hidden)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    stop()
                    onClose()
                },
            ) { Text(stringResource(R.string.cancel)) }
        },
    )
}
