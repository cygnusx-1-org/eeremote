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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.cygnusx1.eeremote.R
import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.TvKind
import org.cygnusx1.eeremote.remote.KnownTv
import org.cygnusx1.eeremote.remote.LanNetworks
import org.cygnusx1.eeremote.remote.Link
import org.cygnusx1.eeremote.remote.RemoteState
import org.cygnusx1.eeremote.remote.TvStore

/** A TV in the list. [found] is null for a paired one that isn't in the network now. */
internal data class ListedTv(val name: String, val kind: TvKind, val found: FoundTv?)

/** The TVs in the network and the paired ones, in an order that doesn't change when one of those comes or goes. */
internal fun listTvs(found: List<FoundTv>, paired: Set<KnownTv>): List<ListedTv> {
    val missing = paired - found.map { KnownTv(it.name, it.kind) }.toSet()
    return (found.map { ListedTv(it.name, it.kind, it) } + missing.map { ListedTv(it.name, it.kind, found = null) })
        .sortedWith(compareBy({ it.name.lowercase() }, { it.name }, { it.kind }))
}

/** The paired TVs are always in the list, and only dimmed while they aren't in the network. */
@Composable
fun ChooseTvScreen(state: RemoteState, store: TvStore, networks: LanNetworks, onChoose: (FoundTv) -> Unit) {
    // Searches while this is on the screen, and no longer
    val found by remember(networks) { networks.tvs() }.collectAsStateWithLifecycle(emptyList())
    // Pairing is done on the remote's screen, so there won't be more of them while this one is there
    val paired = remember(store) { store.pairedTvs }
    val tvs = remember(found, paired) { listTvs(found, paired) }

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
        items(tvs, key = { "${it.kind} ${it.name}" }) { tv -> TvRow(tv, state, onChoose) }
        item {
            Text(
                stringResource(R.string.choose_help), Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TvRow(tv: ListedTv, state: RemoteState, onChoose: (FoundTv) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val current = tv.name == state.tv?.name && tv.kind == state.tv.kind
    // The connected one is there, whether the search has found it yet or not
    val choice = tv.found ?: state.tv.takeIf { current && state.connected }
    val status = when {
        current -> stringResource(if (state.connected) R.string.connected else R.string.connecting)
        else -> tv.found?.host ?: stringResource(R.string.choose_not_found)
    }
    Surface(
        Modifier.alpha(if (choice != null) 1f else DISABLED_ALPHA), shape = RowShape,
        color = if (current) colors.primaryContainer else colors.surfaceContainerHigh,
    ) {
        Row(
            Modifier.fillMaxWidth().clip(RowShape).clickable(enabled = choice != null, role = Role.Button) { choice?.let(onChoose) }
                .heightIn(min = 72.dp).padding(horizontal = 20.dp, vertical = 12.dp),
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
