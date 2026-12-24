package org.cygnusx1.eeremote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.cygnusx1.eeremote.R
import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.remote.LanNetworks
import org.cygnusx1.eeremote.remote.Link
import org.cygnusx1.eeremote.remote.RemoteState

@Composable
fun ChooseTvScreen(state: RemoteState, networks: LanNetworks, onChoose: (FoundTv) -> Unit) {
    // Searches while this is on the screen, and no longer
    val tvs by remember(networks) { networks.tvs() }.collectAsStateWithLifecycle(emptyList())

    LazyColumn(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column {
                Spacer(Modifier.height(24.dp))
                Text(stringResource(R.string.choose_title), style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(16.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.choose_searching), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if ((state.link as? Link.Off)?.pairingEnded == true) {
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.pairing_ended), color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        items(tvs, key = { "${it.kind} ${it.name}" }) { tv -> TvRow(tv, current = tv.isSameAs(state.tv), state, onChoose) }
        item {
            Text(
                stringResource(R.string.choose_help), Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TvRow(tv: FoundTv, current: Boolean, state: RemoteState, onChoose: (FoundTv) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val status = if (current) stringResource(if (state.connected) R.string.connected else R.string.connecting) else tv.host
    Surface(color = if (current) colors.primaryContainer else colors.surfaceContainerHigh, shape = RowShape) {
        Row(
            Modifier.fillMaxWidth().clip(RowShape).clickable(role = Role.Button) { onChoose(tv) }.heightIn(min = 72.dp)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_tv), contentDescription = null, Modifier.size(24.dp))
            Spacer(Modifier.width(20.dp))
            Column {
                Text(tv.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(
                    status, maxLines = 1, style = MaterialTheme.typography.bodySmall,
                    color = if (current) colors.onPrimaryContainer else colors.onSurfaceVariant,
                )
            }
        }
    }
}

private val RowShape = RoundedCornerShape(20.dp)
