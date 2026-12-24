package org.cygnusx1.eeremote.ui

import android.app.Dialog
import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import org.cygnusx1.eeremote.R
import org.cygnusx1.eeremote.protocol.KeyAction
import org.cygnusx1.eeremote.remote.RemoteState

/** The keys the remote has no room for, in a sheet over it. It stays open for the next key, until the user closes it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoreKeysSheet(state: RemoteState, onKey: (keyCode: Int, action: KeyAction) -> Unit, onClose: () -> Unit) {
    // Without the half-open state, which would hide the second row in landscape
    val sheet = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(onClose, sheetState = sheet) {
        VolumeKeysForActivity()

        @Composable
        fun Held(icon: Int, label: Int, keyCode: Int, modifier: Modifier) =
            KeyButton(icon, stringResource(label), state.takes(keyCode), { onKey(keyCode, it) }, modifier)

        // Nothing comes of holding them, or a switch back and forth
        @Composable
        fun Tapped(icon: Int, label: Int, keyCode: Int, modifier: Modifier) =
            TapButton(stringResource(label), state.takes(keyCode), onTap = { onKey(keyCode, KeyAction.Press) }, modifier) {
                Icon(painterResource(icon), contentDescription = null)
            }

        Column(
            Modifier.align(Alignment.CenterHorizontally).widthIn(max = MAX_WIDTH).verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            Arrangement.spacedBy(16.dp),
        ) {
            // Back is on the left everywhere, as the icons have it
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
                    val size = Modifier.weight(1f).height(56.dp)
                    Held(R.drawable.ic_previous, R.string.key_previous, KeyEvent.KEYCODE_MEDIA_PREVIOUS, size)
                    Held(R.drawable.ic_rewind, R.string.key_rewind, KeyEvent.KEYCODE_MEDIA_REWIND, size)
                    Tapped(R.drawable.ic_play_pause, R.string.key_play_pause, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, size)
                    Held(R.drawable.ic_fast_forward, R.string.key_fast_forward, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, size)
                    Held(R.drawable.ic_next, R.string.key_next, KeyEvent.KEYCODE_MEDIA_NEXT, size)
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
                val size = Modifier.weight(1f).height(56.dp)
                Held(R.drawable.ic_menu, R.string.key_menu, KeyEvent.KEYCODE_MENU, size)
                Tapped(R.drawable.ic_settings, R.string.key_settings, KeyEvent.KEYCODE_SETTINGS, size)
                Tapped(R.drawable.ic_input, R.string.key_input, KeyEvent.KEYCODE_TV_INPUT, size)
            }
        }
    }
}

/** The sheet is a window of its own, which gets the phone's volume keys. The activity is what sends them to the TV. */
@Composable
private fun VolumeKeysForActivity() {
    val activity = LocalActivity.current
    val dialog = (LocalView.current.parent as? DialogWindowProvider)?.window?.callback as? Dialog
    DisposableEffect(activity, dialog) {
        dialog?.setOnKeyListener { _, keyCode, event -> isVolumeKey(keyCode) && activity?.dispatchKeyEvent(event) == true }
        onDispose { dialog?.setOnKeyListener(null) }
    }
}
