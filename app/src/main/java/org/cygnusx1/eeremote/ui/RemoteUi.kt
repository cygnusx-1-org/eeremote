package org.cygnusx1.eeremote.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.cygnusx1.eeremote.remote.LanNetworks
import org.cygnusx1.eeremote.remote.Link
import org.cygnusx1.eeremote.remote.RemoteController
import org.cygnusx1.eeremote.remote.TvStore

@Composable
fun RemoteUi(controller: RemoteController, store: TvStore, networks: LanNetworks, controls: Boolean, onControls: (Boolean) -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    var choosing by rememberSaveable { mutableStateOf(false) }

    // Not a plain Box: this also gives the text and icons on it their color, which is black otherwise, in the dark theme too
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        if (choosing || state.tv == null) {
            BackHandler(enabled = state.tv != null) { choosing = false }
            ChooseTvScreen(
                state, store, networks,
                onChoose = { tv ->
                    choosing = false
                    // The one that's already connected: back to its remote
                    if (tv != state.tv || !state.connected) controller.connect(tv)
                },
            )
        } else {
            RemoteScreen(state, controller, store, controls, onControls, onChooseTv = { choosing = true })
            val kind = state.tv?.kind
            val link = state.link
            if (link is Link.NeedsCode && kind != null) {
                CodeDialog(link, kind, onCode = controller::submitCode, onCancel = controller::disconnect)
            }
        }
    }
}
