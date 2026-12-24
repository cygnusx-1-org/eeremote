package org.cygnusx1.eeremote.ui

import android.Manifest
import android.content.pm.PackageManager
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import org.cygnusx1.eeremote.R
import org.cygnusx1.eeremote.protocol.Feature
import org.cygnusx1.eeremote.protocol.KeyAction
import org.cygnusx1.eeremote.protocol.TvKind
import org.cygnusx1.eeremote.remote.Failure
import org.cygnusx1.eeremote.remote.Link
import org.cygnusx1.eeremote.remote.RemoteController
import org.cygnusx1.eeremote.remote.RemoteState
import org.cygnusx1.eeremote.remote.TvStore
import org.cygnusx1.eeremote.remote.Voice

/** Neither the pad nor the rows of buttons get any wider. */
internal val MAX_WIDTH = 560.dp

/** A window as wide as this has more room around everything in landscape. */
private val ROOMY_WIDTH = 840.dp

/** But only if the cutout and the system's bars leave this much of it, which all the buttons need then. */
private val LEAST_ROOMY = 832.dp

/** What the controls need, for all the buttons next to each other and a pad of some size. */
private val LEAST_LANDSCAPE = DpSize(688.dp, 192.dp)
private val LEAST_PORTRAIT = DpSize(344.dp, 456.dp)

/**
 * The remote. Everything is in the same place whether the TV is connected or not, and with either pad: what can't be used is
 * only dimmed, and what comes and goes has its place kept. The sizes are those of Google TV's remote.
 */
@Composable
fun RemoteScreen(
    state: RemoteState, controller: RemoteController, store: TvStore, controls: Boolean, onControls: (Boolean) -> Unit, onChooseTv: () -> Unit,
) {
    var swipePad by rememberSaveable { mutableStateOf(store.swipePad) }
    var findingRemote by rememberSaveable { mutableStateOf(false) }
    var moreKeys by rememberSaveable { mutableStateOf(false) }
    // Opened by a field that got the focus, the keyboard takes over
    LaunchedEffect(state.typing) { if (state.typing) moreKeys = false }

    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
        val landscape = maxWidth > maxHeight
        Column(Modifier.fillMaxSize()) {
            TopBar(
                state, swipePad, controls, landscape, onChooseTv, onDisconnect = controller::disconnect, onFindRemote = { findingRemote = true },
                onSwipePad = {
                    swipePad = it
                    store.swipePad = it
                },
                onControls = onControls,
                onPower = { controller.key(KeyEvent.KEYCODE_POWER, it) },
                onOpenKeyboard = { controller.setTyping(true) },
                onMoreKeys = { moreKeys = true },
            )
            val field = state.field
            if (field != null && state.typing) {
                BackHandler { controller.setTyping(false) }
                TypingPane(field, onText = controller::setText, onAction = controller::performTextAction, onClose = { controller.setTyping(false) })
            } else {
                Controls(state, controller, swipePad, landscape, onMoreKeys = { moreKeys = true })
            }
        }
    }
    if (moreKeys && !state.typing) MoreKeysSheet(state, onKey = controller::key, onClose = { moreKeys = false })
    if (findingRemote) {
        // A Fire TV doesn't say how long its remote rings, and can't make it stop
        FindRemoteDialog(timed = state.tv?.kind != TvKind.FireTv, onSound = controller::findRemote, onClose = { findingRemote = false })
    }
}

/** All of them get smaller where there's too little room, instead of squeezing the last ones. */
@Composable
private fun Controls(state: RemoteState, controller: RemoteController, swipePad: Boolean, landscape: Boolean, onMoreKeys: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val roomy = LocalWindowInfo.current.containerDpSize.width >= ROOMY_WIDTH && maxWidth >= LEAST_ROOMY
        val least = if (landscape) LEAST_LANDSCAPE else LEAST_PORTRAIT
        val scale = minOf(maxWidth / least.width, maxHeight / least.height)
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides if (scale < 1) Density(density.density * scale, density.fontScale) else density) {
            PlacedControls(state, controller, swipePad, landscape, roomy, onMoreKeys)
        }
    }
}

@Composable
private fun PlacedControls(
    state: RemoteState, controller: RemoteController, swipePad: Boolean, landscape: Boolean, roomy: Boolean, onMoreKeys: () -> Unit,
) {
    if (landscape) {
        Row(
            Modifier.fillMaxSize().padding(top = if (roomy) 24.dp else 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Pad(state, controller, swipePad, Modifier.weight(1f).padding(start = 12.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Buttons(
                    state, controller, rowGap = if (roomy) 24.dp else 16.dp,
                    Modifier.padding(start = if (roomy) 40.dp else 16.dp, end = if (roomy) 80.dp else 32.dp),
                )
            }
        }
    } else {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            // The button is under the Power key, and the line stays in the middle
            Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                StatusLine(state, onOpenKeyboard = { controller.setTyping(true) }, Modifier.fillMaxWidth().padding(horizontal = 48.dp))
                MoreKeysButton(state, onMoreKeys, Modifier.align(Alignment.CenterEnd))
            }
            Pad(state, controller, swipePad, Modifier.weight(1f).padding(start = 32.dp, end = 32.dp, bottom = 8.dp))
            Buttons(state, controller, rowGap = 24.dp, Modifier.padding(horizontal = 24.dp))
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** In landscape it also has the status line, in the middle over the buttons, and the way to the other keys. */
@Composable
private fun TopBar(
    state: RemoteState, swipePad: Boolean, controls: Boolean, landscape: Boolean, onChooseTv: () -> Unit, onDisconnect: () -> Unit,
    onFindRemote: () -> Unit, onSwipePad: (Boolean) -> Unit, onControls: (Boolean) -> Unit, onPower: (KeyAction) -> Unit, onOpenKeyboard: () -> Unit,
    onMoreKeys: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(if (landscape) 48.dp else 64.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Surface(
                color = if (state.connected) colors.primaryContainer else colors.surfaceContainerHigh, shape = CircleShape,
            ) {
                Row(
                    Modifier.clip(CircleShape).clickable(onClickLabel = stringResource(R.string.menu), role = Role.Button) { menuOpen = true }
                        .height(40.dp).widthIn(min = 204.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        if (state.connected) {
                            Icon(painterResource(R.drawable.ic_tv), contentDescription = null)
                        } else {
                            CircularProgressIndicator(Modifier.size(20.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                        }
                    }
                    Text(
                        state.tv?.name.orEmpty(), Modifier.weight(1f, fill = false).padding(horizontal = 12.dp), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                    )
                    Icon(painterResource(R.drawable.ic_expand), contentDescription = null)
                }
            }
            DropdownMenu(menuOpen, onDismissRequest = { menuOpen = false }) {
                @Composable
                fun Item(text: Int, checked: Boolean = false, action: () -> Unit) = DropdownMenuItem(
                    text = { Text(stringResource(text)) },
                    trailingIcon = { if (checked) Icon(painterResource(R.drawable.ic_check), contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        action()
                    },
                )
                Item(R.string.menu_choose_tv, action = onChooseTv)
                Item(R.string.menu_disconnect, action = onDisconnect)
                if (state.can(Feature.FIND_REMOTE)) Item(R.string.menu_find_remote, action = onFindRemote)
                HorizontalDivider()
                Item(R.string.menu_arrow_keys, checked = !swipePad) { onSwipePad(false) }
                Item(R.string.menu_swipe_pad, checked = swipePad) { onSwipePad(true) }
                HorizontalDivider()
                Item(R.string.menu_controls, checked = controls) { onControls(!controls) }
            }
        }
        val power = @Composable {
            // Not told by all TVs whether they can: the key is sent anyway
            KeyButton(
                R.drawable.ic_power, stringResource(R.string.key_power), enabled = state.can(Feature.KEYS), onAction = onPower,
                modifier = Modifier.size(40.dp), highlighted = state.connected && state.screenOn,
            )
        }
        if (landscape) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                MoreKeysButton(state, onMoreKeys, Modifier.padding(horizontal = 4.dp))
                StatusLine(state, onOpenKeyboard, Modifier.weight(1f))
                Spacer(Modifier.width(4.dp))
                power()
            }
        } else {
            Spacer(Modifier.width(16.dp))
            power()
        }
    }
}

@Composable
private fun MoreKeysButton(state: RemoteState, onTap: () -> Unit, modifier: Modifier) = TapButton(
    stringResource(R.string.more_keys), enabled = state.can(Feature.KEYS) && !state.typing, onTap, modifier.size(40.dp),
) { Icon(painterResource(R.drawable.ic_more), contentDescription = null) }

/** Why there's no connection, or the way to the keyboard. Its place is kept while there's neither. */
@Composable
private fun StatusLine(state: RemoteState, onOpenKeyboard: () -> Unit, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        val link = state.link
        when {
            link is Link.Connecting -> {
                val style = MaterialTheme.typography.bodyMedium
                Text(
                    stringResource(R.string.connecting) + link.failure?.let { " " + stringResource(it.reason.text, it.host) }.orEmpty(),
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    // A big font gets smaller until the whole reason is in the two lines, and so do the lines
                    style = style.copy(lineHeight = (style.lineHeight.value / style.fontSize.value).em),
                    autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = style.fontSize),
                    color = if (link.failure == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
            }
            state.can(Feature.TEXT) && state.field != null && !state.typing -> AssistChip(
                onClick = onOpenKeyboard,
                label = {
                    Text(
                        stringResource(R.string.open_keyboard), Modifier.padding(end = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize),
                    )
                },
                Modifier.height(40.dp),
                leadingIcon = { Icon(painterResource(R.drawable.ic_keyboard), contentDescription = null, Modifier.padding(start = 8.dp).size(20.dp)) },
            )
        }
    }
}

/** The text for it, which takes the host where that matters. */
@get:StringRes
val Failure.Reason.text: Int
    get() = when (this) {
        Failure.Reason.NotOnWifi -> R.string.failed_not_on_wifi
        Failure.Reason.TimedOut -> R.string.failed_timed_out
        Failure.Reason.Refused -> R.string.failed_refused
        Failure.Reason.Unreachable -> R.string.failed_unreachable
        Failure.Reason.TlsFailed -> R.string.failed_tls
        Failure.Reason.Broken -> R.string.failed_broken
    }

@Composable
private fun Pad(state: RemoteState, controller: RemoteController, swipePad: Boolean, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val size = minOf(maxWidth, maxHeight, MAX_WIDTH)
        val enabled = state.can(Feature.KEYS)
        if (swipePad) SwipePad(enabled, controller::key, Modifier.size(size)) else ArrowPad(enabled, controller::key, Modifier.size(size))
    }
}

@Composable
private fun Buttons(state: RemoteState, controller: RemoteController, rowGap: Dp, modifier: Modifier = Modifier) {
    val keys = state.can(Feature.KEYS)
    val volume = state.can(Feature.VOLUME)
    Column(modifier.widthIn(max = MAX_WIDTH), verticalArrangement = Arrangement.spacedBy(rowGap)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            KeyButton(
                R.drawable.ic_back, stringResource(R.string.key_back), keys, { controller.key(KeyEvent.KEYCODE_BACK, it) }, Modifier.size(80.dp),
                iconSize = 32.dp,
            )
            KeyButton(
                R.drawable.ic_home, stringResource(R.string.key_home), keys, { controller.key(KeyEvent.KEYCODE_HOME, it) }, Modifier.size(128.dp, 96.dp),
                iconSize = 32.dp,
            )
            VoiceButton(state, onToggle = controller::toggleVoice, Modifier.size(80.dp))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TapButton(
                stringResource(R.string.key_mute), volume, onTap = { controller.key(KeyEvent.KEYCODE_VOLUME_MUTE, KeyAction.Press) },
                Modifier.size(72.dp, 56.dp), highlighted = state.muted,
            ) { Icon(painterResource(R.drawable.ic_volume_off), contentDescription = null) }
            Spacer(Modifier.width(24.dp))
            KeyButton(
                R.drawable.ic_volume_down, stringResource(R.string.key_volume_down), volume, { controller.key(KeyEvent.KEYCODE_VOLUME_DOWN, it) },
                Modifier.weight(1f).height(56.dp), iconSize = 32.dp,
            )
            Spacer(Modifier.width(4.dp))
            KeyButton(
                R.drawable.ic_volume_up, stringResource(R.string.key_volume_up), volume, { controller.key(KeyEvent.KEYCODE_VOLUME_UP, it) },
                Modifier.weight(1f).height(56.dp), iconSize = 32.dp,
            )
        }
    }
}

@Composable
private fun VoiceButton(state: RemoteState, onToggle: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val denied = stringResource(R.string.microphone_denied)
    val askToRecord = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onToggle() else Toast.makeText(context, denied, Toast.LENGTH_LONG).show()
    }
    val active = state.voice != Voice.Off
    TapButton(
        stringResource(if (active) R.string.voice_stop else R.string.voice_search), enabled = state.can(Feature.VOICE),
        onTap = {
            val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (active || allowed) onToggle() else askToRecord.launch(Manifest.permission.RECORD_AUDIO)
        },
        modifier, highlighted = active,
    ) {
        when (val voice = state.voice) {
            Voice.Off -> Icon(painterResource(R.drawable.ic_mic), contentDescription = null, Modifier.size(32.dp))
            Voice.Starting -> CircularProgressIndicator(Modifier.size(32.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
            is Voice.Recording -> LevelBars(voice.level)
        }
    }
}
