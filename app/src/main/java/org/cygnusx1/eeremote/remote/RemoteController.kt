package org.cygnusx1.eeremote.remote

import java.io.IOException
import java.security.cert.X509Certificate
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.cygnusx1.eeremote.protocol.AnotherTvException
import org.cygnusx1.eeremote.protocol.ClientIdentity
import org.cygnusx1.eeremote.protocol.DeviceInfo
import org.cygnusx1.eeremote.protocol.Feature
import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.KeyAction
import org.cygnusx1.eeremote.protocol.NotPairedException
import org.cygnusx1.eeremote.protocol.Pairing
import org.cygnusx1.eeremote.protocol.PairingEndedException
import org.cygnusx1.eeremote.protocol.PhoneMessage
import org.cygnusx1.eeremote.protocol.RemoteConnection
import org.cygnusx1.eeremote.protocol.SocketMaker
import org.cygnusx1.eeremote.protocol.TurnedDownException
import org.cygnusx1.eeremote.protocol.TvMessage
import org.cygnusx1.eeremote.protocol.WrongCodeException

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
}

/**
 * The remote: keeps the connection to the chosen TV and sends what the user does.
 *
 * Everything runs on [scope]'s dispatcher, which has to be one thread (the main one, in the app). Only the network and the
 * microphone have threads of their own.
 */
class RemoteController(
    private val scope: CoroutineScope, private val store: TvStore, private val sockets: SocketMaker, private val device: DeviceInfo,
    private val microphone: Microphone, private val loadIdentity: () -> ClientIdentity, private val tvs: () -> Flow<List<FoundTv>>,
) {
    private val mutableState = MutableStateFlow(RemoteState())
    val state: StateFlow<RemoteState> = mutableState.asStateFlow()

    private var identity: ClientIdentity? = null
    private var session: Job? = null
    private var leaving: Job? = null
    private var connection: RemoteConnection? = null
    private var typedCode: CompletableDeferred<String>? = null
    private var voice: Job? = null
    private val text = TextSync(::send)

    /** The app is on the screen: connects to the last TV, or keeps the connection it still has. */
    fun onShown() {
        leaving?.cancel()
        leaving = null
        val tv = store.lastTv
        if (session == null && tv != null) start(tv)
    }

    /** The app isn't on the screen anymore. The connection stays a little, for a turned phone or a quick look elsewhere. */
    fun onHidden() {
        stopVoice()
        leaving?.cancel()
        leaving = scope.launch {
            delay(STAY_CONNECTED)
            end(Link.Off())
        }
    }

    fun connect(tv: FoundTv) {
        store.lastTv = tv
        start(tv)
    }

    /** Leaves the TV until the user chooses one again. It stays paired. */
    fun disconnect() {
        store.lastTv = null
        end(Link.Off())
    }

    fun submitCode(code: String) {
        val waiting = typedCode ?: return
        typedCode = null
        mutableState.update { it.copy(link = (it.link as? Link.NeedsCode)?.copy(checking = true) ?: it.link) }
        waiting.complete(code)
    }

    fun key(keyCode: Int, action: KeyAction) {
        send(PhoneMessage.key(keyCode, action))
        if (action != KeyAction.Up) {
            text.onKey()
            showField()
        }
    }

    fun setText(newText: String) {
        text.setText(newText)
        showField()
    }

    fun setTyping(typing: Boolean) = mutableState.update { it.copy(typing = typing && it.field != null) }

    fun performTextAction() = text.performAction()

    fun findRemote(start: Boolean) = send(PhoneMessage.findRemote(start))

    /** Starts the TV's voice search, or ends the recording for it. The app has to be allowed to record. */
    fun toggleVoice() {
        if (state.value.voice != Voice.Off) {
            stopVoice()
            return
        }
        send(PhoneMessage.key(KEYCODE_SEARCH, KeyAction.Press))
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
        val identity = identity ?: withContext(Dispatchers.IO) { loadIdentity() }.also { identity = it }
        var tv = chosen
        var certificate = store.certificateOf(tv.name)
        var wrongCode = false
        var failures = 0
        var turnedDown = 0
        while (true) {
            try {
                val paired = certificate ?: pair(tv, identity, wrongCode).also { store.setCertificate(tv.name, it) }
                certificate = paired
                wrongCode = false
                val opened = RemoteConnection(sockets, identity, device, tv.host, tv.port, paired)
                connection = opened
                opened.hold { message ->
                    if (message == TvMessage.SetActive) {
                        failures = 0
                        turnedDown = 0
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
                certificate = null
            } catch (e: AnotherTvException) {
                // Two TVs that got each other's address, or this one with a new certificate after a reset. Pairing without
                // asking the network which it is would put the code on the wrong screen.
                val named = withTimeoutOrNull(FIND_TIMEOUT) { find(tv.name) { true } }
                if (named == null) {
                    mutableState.update { it.copy(link = Link.Connecting(Failure(Failure.Reason.Unreachable, tv.host))) }
                } else if (named == tv) {
                    certificate = null
                } else {
                    tv = moveTo(named)
                }
            } catch (e: IOException) {
                onConnectionEnded()
                turnedDown = if (e is TurnedDownException) turnedDown + 1 else 0
                // After a pairing that didn't come about, the old one gets its chance again
                certificate = if (turnedDown == TURNED_DOWN_MEANS_FORGOTTEN) null else store.certificateOf(tv.name)
                val failure = Failure.of(e, tv.host)
                mutableState.update { it.copy(link = Link.Connecting(failure)) }
                tv = waitForNextTry(tv, failures++)
            }
        }
    }

    private suspend fun pair(tv: FoundTv, identity: ClientIdentity, wrongCode: Boolean): X509Certificate =
        Pairing(sockets, identity, device).pair(tv.host, tv.port) {
            // Asked for on a network thread
            withContext(scope.coroutineContext[ContinuationInterceptor]!!) {
                val code = CompletableDeferred<String>()
                typedCode = code
                mutableState.update { it.copy(link = Link.NeedsCode(wrongCode)) }
                code.await()
            }
        }

    /** Waits longer after each failure. A TV that shows up under another address meanwhile is tried there at once. */
    private suspend fun waitForNextTry(tv: FoundTv, failures: Int): FoundTv {
        val pause = (FIRST_PAUSE shl failures.coerceAtMost(10)).coerceAtMost(LONGEST_PAUSE)
        return withTimeoutOrNull(pause) { find(tv.name) { it != tv } }?.let(::moveTo) ?: tv
    }

    /** Searches the network for the TV of that name for as long as it takes. */
    private suspend fun find(name: String, wanted: (FoundTv) -> Boolean): FoundTv =
        tvs().mapNotNull { found -> found.find { it.name == name && wanted(it) } }.first()

    private fun moveTo(tv: FoundTv): FoundTv {
        store.lastTv = tv
        mutableState.update { it.copy(tv = tv) }
        return tv
    }

    private fun onMessage(message: TvMessage) {
        when (message) {
            is TvMessage.Configure -> mutableState.update { it.copy(features = message.features and Feature.USED) }
            TvMessage.SetActive -> mutableState.update { it.copy(link = Link.On) }
            is TvMessage.ScreenOn -> mutableState.update { it.copy(screenOn = message.on) }
            is TvMessage.Volume -> mutableState.update { it.copy(muted = message.muted) }
            is TvMessage.FieldFocused -> {
                text.onFieldFocused(message)
                showField()
            }
            is TvMessage.TextChanged -> {
                text.onTextChanged(message)
                showField()
            }
            is TvMessage.VoiceRequested -> onVoiceRequested(message.session)
            is TvMessage.VoiceStopped -> stopVoice()
            is TvMessage.Ping, is TvMessage.Other -> Unit
        }
    }

    private fun onVoiceRequested(session: Int) {
        // Only when the user has just asked for it here: a TV may ask at any time, e.g. for its own remote's button
        if (state.value.voice != Voice.Starting) {
            send(PhoneMessage.voiceEnd(session))
            return
        }
        voice?.cancel()
        voice = scope.launch {
            send(PhoneMessage.voiceBegin(session))
            setVoice(Voice.Recording(0f))
            val meter = LevelMeter()
            try {
                microphone.record().collect { samples ->
                    send(PhoneMessage.voiceChunk(samples))
                    meter.add(samples)?.let { setVoice(Voice.Recording(it)) }
                }
            } catch (e: IOException) {
                // No microphone to be had: the TV's search stays open for the keyboard
            } finally {
                send(PhoneMessage.voiceEnd(session))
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
        text.clear()
        mutableState.update { it.copy(features = 0, screenOn = true, muted = false, field = null, typing = false) }
    }

    private fun setVoice(voice: Voice) = mutableState.update { it.copy(voice = voice) }

    private fun showField() = mutableState.update {
        val field = text.field
        val typing = if (field?.number == it.field?.number) it.typing else field?.known == true
        it.copy(field = field, typing = typing)
    }

    private fun send(message: ByteArray) {
        connection?.send(message)
    }

    private companion object {
        const val KEYCODE_SEARCH = 84
        const val TURNED_DOWN_MEANS_FORGOTTEN = 3
        const val STAY_CONNECTED = 5_000L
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
