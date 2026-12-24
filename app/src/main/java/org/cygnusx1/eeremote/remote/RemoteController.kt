package org.cygnusx1.eeremote.remote

import java.io.IOException
import kotlin.coroutines.ContinuationInterceptor
import kotlin.math.sqrt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.cygnusx1.eeremote.protocol.AndroidTvProtocol
import org.cygnusx1.eeremote.protocol.AnotherTvException
import org.cygnusx1.eeremote.protocol.ClientIdentity
import org.cygnusx1.eeremote.protocol.DeviceInfo
import org.cygnusx1.eeremote.protocol.Feature
import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.KeyAction
import org.cygnusx1.eeremote.protocol.MovedException
import org.cygnusx1.eeremote.protocol.NotPairedException
import org.cygnusx1.eeremote.protocol.Paired
import org.cygnusx1.eeremote.protocol.PairingEndedException
import org.cygnusx1.eeremote.protocol.PhoneMessage
import org.cygnusx1.eeremote.protocol.SocketMaker
import org.cygnusx1.eeremote.protocol.TurnedDownException
import org.cygnusx1.eeremote.protocol.TvConnection
import org.cygnusx1.eeremote.protocol.TvKind
import org.cygnusx1.eeremote.protocol.TvMessage
import org.cygnusx1.eeremote.protocol.TvProtocol
import org.cygnusx1.eeremote.protocol.WrongCodeException
import org.cygnusx1.eeremote.protocol.firetv.FireTvKey
import org.cygnusx1.eeremote.protocol.firetv.FireTvProtocol

sealed interface Link {
    /** No TV is chosen. [pairingEnded] when that's because someone dismissed the code on the TV. */
    data class Off(val pairingEnded: Boolean = false) : Link

    /** Trying, again and again. [failure] is the last try's. */
    data class Connecting(val failure: Failure? = null) : Link

    /** The TV shows a code. [checking] while the typed one is on its way. */
    data class NeedsCode(val wrongCode: Boolean, val checking: Boolean = false) : Link

    data object On : Link
}

sealed interface Voice {
    data object Off : Voice

    /** The TV was asked for a voice search and hasn't asked for the microphone yet. */
    data object Starting : Voice

    /** @param level how loud it is, 0 to 1 */
    data class Recording(val level: Float) : Voice
}

/** @param typing whether the keyboard is open instead of the keys. It opens by itself for a field the TV tells about. */
data class RemoteState(
    val tv: FoundTv? = null, val link: Link = Link.Off(), val features: Int = 0, val screenOn: Boolean = true, val muted: Boolean = false,
    val field: TvField? = null, val typing: Boolean = false, val voice: Voice = Voice.Off,
) {
    val connected get() = link == Link.On

    fun can(feature: Int) = connected && features and feature != 0

    /** Whether the TV takes this key. An Android TV takes them all, a Fire TV has requests for some only. */
    fun takes(keyCode: Int) = can(Feature.KEYS) && (tv?.kind != TvKind.FireTv || FireTvKey.of(keyCode) != null)
}

/** What has the remote's keys outside the app. */
enum class Controls { Notification, Tile }

/**
 * The remote: keeps the connection to the chosen TV and sends what the user does.
 *
 * Everything runs on [scope]'s dispatcher, which has to be one thread (the main one, in the app). Only the network and the
 * microphone have threads of their own.
 *
 * @param isInLocalNetwork whether the phone has a network that a TV could be in. Without one, every failure is put down to that.
 */
class RemoteController(
    private val scope: CoroutineScope, private val store: TvStore, private val sockets: SocketMaker, private val device: DeviceInfo,
    private val microphone: Microphone, private val loadIdentity: () -> ClientIdentity, private val tvs: () -> Flow<List<FoundTv>>,
    private val isInLocalNetwork: () -> Boolean = { true },
    private val fireTv: TvProtocol = FireTvProtocol(sockets, phoneName = "${device.maker} ${device.model}", tvs = tvs),
) {
    private val mutableState = MutableStateFlow(RemoteState())
    val state: StateFlow<RemoteState> = mutableState.asStateFlow()

    private var androidTv: TvProtocol? = null
    private var session: Job? = null
    private var leaving: Job? = null
    private var connection: TvConnection? = null
    private var typedCode: CompletableDeferred<String>? = null
    private var voice: Job? = null
    private val text = TextSync(::send)
    private var catchingUp: Job? = null

    /** Until the app says otherwise: the phone may have started it for the tile alone. */
    private val appHidden = MutableStateFlow(true)
    private val controlsShown = mutableSetOf<Controls>()
    private var early = emptyList<EarlyPress>()

    /** Whether someone wants the TV right now, so that the next try comes without a pause before it. */
    private val hurried = MutableStateFlow(false)

    private class EarlyPress(val keyCode: Int, val feature: Int, val time: Long) {
        val lapsed get() = System.nanoTime() - time > EARLY_PRESS_LASTS
    }

    /** The app is on the screen: connects to the last TV, or keeps the connection it still has. */
    fun onShown() {
        appHidden.value = false
        stay()
    }

    /** The app isn't on the screen anymore. */
    fun onHidden() {
        stopVoice()
        appHidden.value = true
        leaveUnlessNeeded()
    }

    /** These controls can be used. They need the connection as much as the app does. */
    fun onControlsShown(controls: Controls) {
        controlsShown += controls
        stay()
    }

    fun onControlsHidden(controls: Controls) {
        controlsShown -= controls
        leaveUnlessNeeded()
    }

    private fun stay() {
        leaving?.cancel()
        leaving = null
        val tv = store.lastTv
        if (session != null) hurry() else if (tv != null) start(tv)
    }

    private fun hurry() {
        if (!state.value.connected) hurried.value = true
    }

    /** The connection stays a little, for a turned phone or a quick look elsewhere. */
    private fun leaveUnlessNeeded() {
        if (!appHidden.value || controlsShown.isNotEmpty()) return
        leaving?.cancel()
        leaving = scope.launch {
            delay(STAY_CONNECTED)
            end(Link.Off())
        }
    }

    fun connect(tv: FoundTv) {
        store.lastTv = tv
        early = emptyList()
        start(tv)
    }

    /** Leaves the TV until the user chooses one again. It stays paired. */
    fun disconnect() {
        store.lastTv = null
        early = emptyList()
        end(Link.Off())
    }

    fun submitCode(code: String) {
        val waiting = typedCode ?: return
        typedCode = null
        mutableState.update { it.copy(link = (it.link as? Link.NeedsCode)?.copy(checking = true) ?: it.link) }
        waiting.complete(code)
    }

    fun key(keyCode: Int, action: KeyAction) {
        send(PhoneMessage.Key(keyCode, action))
        if (action != KeyAction.Up) syncText { onKey() }
    }

    /**
     * Presses a key of the controls outside the app, if the TV has its [feature]. The connection may only just be coming about
     * then, with the screen that went on, so the key waits for it a little.
     */
    fun press(keyCode: Int, feature: Int) {
        if (!state.value.connected) {
            early = early.filterNot { it.lapsed } + EarlyPress(keyCode, feature, System.nanoTime())
            hurry()
        } else if (state.value.can(feature)) {
            key(keyCode, KeyAction.Press)
        }
    }

    fun setText(newText: String) = syncText { setText(newText) }

    fun setTyping(typing: Boolean) = mutableState.update { it.copy(typing = typing && it.field != null) }

    fun performTextAction() = text.performAction()

    fun findRemote(start: Boolean) = send(PhoneMessage.FindRemote(start))

    /** Starts the TV's voice search, or ends the recording for it. The app has to be allowed to record. */
    fun toggleVoice() {
        if (state.value.voice != Voice.Off) {
            stopVoice()
            return
        }
        send(PhoneMessage.Key(KEYCODE_SEARCH, KeyAction.Press))
        setVoice(Voice.Starting)
        voice = scope.launch {
            // Some TVs open the search without ever asking for the microphone
            delay(VOICE_TIMEOUT)
            setVoice(Voice.Off)
        }
    }

    private fun start(tv: FoundTv) {
        end(Link.Connecting())
        mutableState.update { it.copy(tv = tv) }
        session = scope.launch { stayConnected(tv) }
    }

    private fun end(link: Link) {
        session?.cancel()
        session = null
        typedCode = null
        onConnectionEnded()
        mutableState.update { RemoteState(link = link) }
    }

    private suspend fun stayConnected(chosen: FoundTv) {
        val protocol = protocolOf(chosen.kind)
        var tv = chosen
        var pairing = store.pairingOf(tv)
        var wrongCode = false
        var failures = 0
        var turnedDown = 0
        while (true) {
            try {
                val paired = pairing ?: pair(tv, protocol, wrongCode).also { store.setPairing(tv, it) }
                pairing = paired
                wrongCode = false
                val opened = protocol.connection(tv, paired)
                connection = opened
                opened.hold { message ->
                    if (message == TvMessage.SetActive) {
                        failures = 0
                        turnedDown = 0
                        hurried.value = false
                    }
                    onMessage(message)
                }
            } catch (e: WrongCodeException) {
                wrongCode = true
            } catch (e: PairingEndedException) {
                // Trying again would put a new code on the TV each time someone there dismisses it
                store.lastTv = null
                session = null
                mutableState.update { RemoteState(link = Link.Off(pairingEnded = true)) }
                return
            } catch (e: NotPairedException) {
                onForgotten()
                pairing = null
            } catch (e: MovedException) {
                onForgotten()
                tv = moveTo(e.tv)
            } catch (e: AnotherTvException) {
                onForgotten()
                // Two TVs that got each other's address, or this one with a new certificate after a reset. Pairing without
                // asking the network which it is would put the code on the wrong screen.
                val named = withTimeoutOrNull(FIND_TIMEOUT) { find(tv) { true } }
                if (named == null) {
                    mutableState.update { it.copy(link = Link.Connecting(Failure(Failure.Reason.Unreachable, tv.host))) }
                } else if (named == tv) {
                    pairing = null
                } else {
                    tv = moveTo(named)
                }
            } catch (e: IOException) {
                onConnectionEnded()
                turnedDown = if (e is TurnedDownException) turnedDown + 1 else 0
                // After a pairing that didn't come about, the old one gets its chance again
                pairing = if (turnedDown == TURNED_DOWN_MEANS_FORGOTTEN) null else store.pairingOf(tv)
                // Asked only now: a phone that is the TV's hotspot is in none either, and may well reach it
                val failure = if (isInLocalNetwork()) Failure.of(e, tv.host) else Failure(Failure.Reason.NotOnWifi, tv.host)
                mutableState.update { it.copy(link = Link.Connecting(failure)) }
                tv = waitForNextTry(tv, failures++)
            }
        }
    }

    private suspend fun protocolOf(kind: TvKind): TvProtocol = when (kind) {
        TvKind.AndroidTv -> androidTv ?: AndroidTvProtocol(sockets, withContext(Dispatchers.IO) { loadIdentity() }, device).also { androidTv = it }
        TvKind.FireTv -> fireTv
    }

    private suspend fun pair(tv: FoundTv, protocol: TvProtocol, wrongCode: Boolean): Paired {
        // The controls outside the app can't take a code, and it shouldn't come up on the TV out of nowhere
        appHidden.first { !it }
        return protocol.pair(tv) {
            // Asked for on a network thread
            withContext(scope.coroutineContext[ContinuationInterceptor]!!) {
                val code = CompletableDeferred<String>()
                typedCode = code
                mutableState.update { it.copy(link = Link.NeedsCode(wrongCode)) }
                code.await()
            }
        }
    }

    /**
     * Waits longer after each failure, unless someone wants the TV right now. A TV that shows up under another address meanwhile
     * is tried there at once.
     */
    private suspend fun waitForNextTry(tv: FoundTv, failures: Int): FoundTv {
        val pause = (FIRST_PAUSE shl failures.coerceAtMost(10)).coerceAtMost(LONGEST_PAUSE)
        val moved = withTimeoutOrNull(pause) {
            merge(flow<FoundTv?> { emit(find(tv) { it != tv }) }, hurried.filter { it }.map { null }).first()
        }
        hurried.value = false
        return moved?.let(::moveTo) ?: tv
    }

    /** Searches the network for the TV by its name for as long as it takes. */
    private suspend fun find(tv: FoundTv, wanted: (FoundTv) -> Boolean): FoundTv =
        tvs().mapNotNull { found -> found.find { it.isSameAs(tv) && wanted(it) } }.first()

    private fun moveTo(tv: FoundTv): FoundTv {
        store.lastTv = tv
        mutableState.update { it.copy(tv = tv) }
        return tv
    }

    private fun onMessage(message: TvMessage) {
        when (message) {
            is TvMessage.Configure -> mutableState.update { it.copy(features = message.features and Feature.USED) }
            TvMessage.SetActive -> {
                mutableState.update { it.copy(link = Link.On) }
                val waiting = early.filterNot { it.lapsed }
                early = emptyList()
                for (press in waiting) press(press.keyCode, press.feature)
            }
            is TvMessage.ScreenOn -> mutableState.update { it.copy(screenOn = message.on) }
            is TvMessage.Volume -> mutableState.update { it.copy(muted = message.muted) }
            is TvMessage.FieldFocused -> syncText { onFieldFocused(message) }
            TvMessage.FieldLeft -> syncText { clear() }
            is TvMessage.TextChanged -> syncText { onTextChanged(message) }
            is TvMessage.VoiceRequested -> onVoiceRequested(message.session)
            is TvMessage.VoiceStopped -> stopVoice()
            is TvMessage.Ping, is TvMessage.Other -> Unit
        }
    }

    private fun onVoiceRequested(session: Int) {
        // Only when the user has just asked for it here: a TV may ask at any time, e.g. for its own remote's button
        if (state.value.voice != Voice.Starting) {
            send(PhoneMessage.VoiceEnd(session))
            return
        }
        voice?.cancel()
        voice = scope.launch {
            send(PhoneMessage.VoiceBegin(session))
            setVoice(Voice.Recording(0f))
            val meter = LevelMeter()
            try {
                microphone.record().collect { samples ->
                    send(PhoneMessage.VoiceChunk(samples))
                    meter.add(samples)?.let { setVoice(Voice.Recording(it)) }
                }
            } catch (e: IOException) {
                // No microphone to be had: the TV's search stays open for the keyboard
            } finally {
                send(PhoneMessage.VoiceEnd(session))
            }
            setVoice(Voice.Off)
        }
    }

    private fun stopVoice() {
        voice?.cancel()
        voice = null
        setVoice(Voice.Off)
    }

    private fun onConnectionEnded() {
        stopVoice()
        connection = null
        syncText { clear() }
        mutableState.update { it.copy(features = 0, screenOn = true, muted = false, field = null, typing = false) }
    }

    /** The TV isn't the one this was connected to, or doesn't know it. An Android TV tells at once, a Fire TV at any time. */
    private fun onForgotten() {
        onConnectionEnded()
        // Why the last try failed stays, or it would come and go with each one
        mutableState.update { if (it.connected) it.copy(link = Link.Connecting()) else it }
    }

    private fun setVoice(voice: Voice) = mutableState.update { it.copy(voice = voice) }

    /** Every [change] of the text shows, and gives the TV its time to tell the text back anew. */
    private fun syncText(change: TextSync.() -> Unit) {
        text.change()
        mutableState.update {
            val field = text.field
            val typing = if (field?.number == it.field?.number) it.typing else field?.known == true
            it.copy(field = field, typing = typing)
        }
        catchingUp?.cancel()
        catchingUp = if (!text.isWaiting) null else scope.launch {
            delay(TV_TELLS_WITHIN)
            syncText { catchUp() }
        }
    }

    private fun send(message: PhoneMessage) {
        connection?.send(message)
    }

    private companion object {
        const val KEYCODE_SEARCH = 84
        const val TURNED_DOWN_MEANS_FORGOTTEN = 3
        const val STAY_CONNECTED = 5_000L

        /** Longer than any TV takes: a change sent twice before the first one is there would be in the text twice. */
        const val TV_TELLS_WITHIN = 1_500L
        const val EARLY_PRESS_LASTS = 3_000_000_000L
        const val VOICE_TIMEOUT = 5_000L
        const val FIND_TIMEOUT = 5_000L
        const val FIRST_PAUSE = 500L
        const val LONGEST_PAUSE = 5_000L
    }
}

/** How loud a recording is, a few times a second. */
internal class LevelMeter {
    private var sum = 0.0
    private var count = 0

    /** @return the level since the last one returned, 0 to 1, or null when it's too soon for another */
    fun add(samples: ByteArray): Float? {
        for (index in 0 until samples.size - 1 step 2) {
            val sample = (samples[index].toInt() and 0xFF) or (samples[index + 1].toInt() shl 8)
            sum += (sample * sample).toDouble()
            count++
        }
        if (count < PhoneMessage.VOICE_SAMPLE_RATE / LEVELS_PER_SECOND) return null
        val level = (sqrt(sum / count) / LOUD).coerceAtMost(1.0).toFloat()
        sum = 0.0
        count = 0
        return level
    }

    private companion object {
        const val LEVELS_PER_SECOND = 15

        /** Of a voice close to the phone */
        const val LOUD = 4_000.0
    }
}
