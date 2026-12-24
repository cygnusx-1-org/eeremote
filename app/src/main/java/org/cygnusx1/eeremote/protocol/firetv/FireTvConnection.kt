package org.cygnusx1.eeremote.protocol.firetv

import java.io.IOException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import org.cygnusx1.eeremote.protocol.AnotherTvException
import org.cygnusx1.eeremote.protocol.Feature
import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.KeyAction
import org.cygnusx1.eeremote.protocol.MovedException
import org.cygnusx1.eeremote.protocol.NotPairedException
import org.cygnusx1.eeremote.protocol.Paired
import org.cygnusx1.eeremote.protocol.PhoneMessage
import org.cygnusx1.eeremote.protocol.SocketMaker
import org.cygnusx1.eeremote.protocol.TvConnection
import org.cygnusx1.eeremote.protocol.TvMessage
import org.cygnusx1.eeremote.protocol.causes
import org.cygnusx1.eeremote.protocol.firetv.FireTvApi.Press
import org.cygnusx1.eeremote.protocol.relay
import org.cygnusx1.eeremote.protocol.withTlsConnection

/**
 * The connection to a Fire TV, which only answers requests. So it's asked about its keyboard again and again, which also shows
 * whether it's still there.
 *
 * Its remote service ends when nobody uses it. Then the connection rests: it counts as one, and the next key wakes the TV. It
 * isn't woken for less, because that switches on the TV set.
 *
 * @param held the keys that are down on this TV. They outlast the connection: the TV repeats them until it's told to stop.
 * @param announced searches the network for where the TV is now
 */
internal class FireTvConnection(
    private val sockets: SocketMaker, private val tv: FoundTv, private val ports: FireTvPorts, private val paired: Paired,
    private val maker: X509Certificate, private val held: MutableSet<FireTvKey>, private val announced: suspend () -> FoundTv?,
) : TvConnection {
    // One request after the other, in order. Without a limit: a dropped "key up" would leave the key held on the TV.
    private val outgoing = Channel<PhoneMessage>(Channel.UNLIMITED)
    private val dial = Dial(sockets, tv.host, ports.wake)

    /** Taken from [outgoing] and not answered yet. */
    private var current: PhoneMessage? = null
    private var active = false
    private var wakesUntil: Long? = null
    private var powerKey = FireTvKey.Power

    /** A volume key that is down, and when it's been down for long enough to be held. */
    private var pressed: Pair<FireTvKey, Long>? = null

    private var nextQuestion = 0L
    private var keyboard = Keyboard.Hidden
    private var hint = ""
    private var fields = 0

    /** The phone has pressed the key for the next field since the last question. */
    private var wentOn = false

    @Volatile
    private var voice: Voice? = null
    private var voices = 0

    private class Voice(val session: Int) {
        val samples = Channel<ByteArray>(Channel.UNLIMITED)

        @Volatile
        var endedHere = false
        var job: Job? = null

        fun end() {
            endedHere = true
            samples.close()
        }
    }

    /** The TV's one, on its screen. [Untold] is what old TVs say about it. */
    private enum class Keyboard { Hidden, Shown, Untold }

    override fun send(message: PhoneMessage) {
        // Past the other messages, which wait for their answers
        if (message is PhoneMessage.VoiceChunk) voice?.samples?.trySend(message.samples) else outgoing.trySend(message)
    }

    override suspend fun hold(onMessage: (TvMessage) -> Unit) = relay(onMessage) { incoming -> coroutineScope { stay(incoming) } }

    private suspend fun CoroutineScope.stay(incoming: SendChannel<TvMessage>) {
        var again = false
        while (true) {
            var begun = false
            var worked = false
            try {
                withTlsConnection(sockets, tv.host, tv.port, identity = null, paired.certificate, ANSWER_TIMEOUT, maker) { connection ->
                    val api = FireTvApi(connection.socket, tv.host, tv.port, paired.token)
                    begin(api, incoming)
                    begun = true
                    wakesUntil = null
                    while (true) {
                        serve(api, incoming, scope = this@stay)
                        worked = true
                        again = false
                    }
                }
            } catch (e: NotPairedException) {
                throw e
            } catch (e: IOException) {
                val wakesUntil = wakesUntil
                // The TV may have got that, only its answer didn't come
                if (begun && e is SocketTimeoutException) current = null
                when {
                    e.causes().any { it is CertificateException } -> throw AnotherTvException(e)
                    // The TV ends a connection it finds idle. What was on its way then didn't arrive, and is sent again, once.
                    worked && e !is SocketTimeoutException -> {
                        if (again) current = null
                        again = true
                    }
                    wakesUntil != null -> if (now() < wakesUntil) delay(WAKE_STEP) else throw e
                    // Nobody there at all, or something else at this address
                    !dial.isThere() -> throw e
                    else -> rest(incoming)
                }
            }
        }
    }

    private suspend fun begin(api: FireTvApi, incoming: SendChannel<TvMessage>) {
        checkPaired(api)
        // The older one on older TVs, which tells less
        val about = Json.read((api.get("/v1/FireTV2").takeIf { it.isOk } ?: api.get("/v1/FireTV")).body)
        // Of no use when there's no TV set to switch off with it
        powerKey = if (about["powerCapabilityLevelOfSupport"] == NOT_SUPPORTED) FireTvKey.Sleep else FireTvKey.Power
        activate(incoming, featuresOf(about))
        // The phone may have let go of them meanwhile
        pressed = null
        for (key in held.toList()) {
            api.key(key, Press.Up)
            held -= key
        }
    }

    private suspend fun activate(incoming: SendChannel<TvMessage>, features: Int) {
        incoming.send(TvMessage.Configure(features, model = "", maker = ""))
        if (active) return
        active = true
        // It doesn't tell, and a lit button would say that it's on
        incoming.send(TvMessage.ScreenOn(false))
        incoming.send(TvMessage.SetActive)
    }

    private fun checkPaired(api: FireTvApi) {
        if (api.get("/v1/FireTV/status").status in REFUSED) throw NotPairedException()
    }

    /** Waits for a key that's worth waking the TV for, but not for too long: someone else may have done that. */
    private suspend fun rest(incoming: SendChannel<TvMessage>) {
        if (!active) {
            // At rest nothing proves that it's this TV. After a restart of the router two may have got each other's address,
            // and a key would wake the wrong one.
            val announced = withTimeoutOrNull(ANNOUNCED_WITHIN) { announced() }
            if (announced != null && announced != tv) throw MovedException(announced)
            activate(incoming, FEATURES or Feature.VOLUME)
        }
        if (keyboard != Keyboard.Untold) setKeyboard(Keyboard.Hidden, "", incoming)
        val message = current ?: next(REST_CHECK) ?: return
        current = null
        if (message is PhoneMessage.VoiceEnd && message.session == voice?.session) voice?.end()
        val wakes = message is PhoneMessage.Key && message.action != KeyAction.Up || message == PhoneMessage.FindRemote(true)
        if (!wakes) return
        // Waking switches on the TV set, and the power key would switch it off again
        if ((message as? PhoneMessage.Key)?.keyCode != FireTvKey.Power.code) current = message
        dial.wake()
        wakesUntil = now() + WAKE_TIMEOUT
    }

    /** Sends the next message, or asks about the keyboard when it's time to. */
    private suspend fun serve(api: FireTvApi, incoming: SendChannel<TvMessage>, scope: CoroutineScope) {
        val pressed = pressed
        val next = minOf(nextQuestion, pressed?.second ?: Long.MAX_VALUE)
        val message = current ?: next((next - now()).coerceAtLeast(0))
        if (message != null) {
            current = message
            when (message) {
                is PhoneMessage.Key -> key(api, message, incoming, scope)
                is PhoneMessage.ReplaceText -> request(api) { post("/v1/FireTV/keyboard", Json.write("text", message.text)) }
                is PhoneMessage.InsertText -> insert(api, message.text)
                PhoneMessage.DeleteCharacter -> request(api) { key(FireTvKey.Backspace, Press.Once) }
                is PhoneMessage.EditorAction -> {
                    // On the TV's keyboard this key is the field's own action
                    request(api) { key(FireTvKey.PlayPause, Press.Once) }
                    wentOn = true
                    askKeyboardSoon()
                }
                is PhoneMessage.VoiceEnd -> if (message.session == voice?.session) endVoice(api)
                is PhoneMessage.FindRemote -> if (message.start) request(api) { post("/v1/FireTV/ringRemotes") }
                is PhoneMessage.VoiceBegin, is PhoneMessage.VoiceChunk -> Unit
            }
            current = null
        } else if (pressed != null && now() >= pressed.second) {
            this.pressed = null
            holdDown(api, pressed.first)
        } else if (now() >= nextQuestion) {
            askKeyboard(api, incoming)
        }
    }

    /** Not withTimeout() around a receive(), which can lose a message. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun next(within: Long): PhoneMessage? = outgoing.tryReceive().getOrNull() ?: select {
        outgoing.onReceive { it }
        onTimeout(within) { null }
    }

    private suspend fun key(api: FireTvApi, message: PhoneMessage.Key, incoming: SendChannel<TvMessage>, scope: CoroutineScope) {
        val action = message.action
        if (message.keyCode == KEYCODE_SEARCH) {
            if (action != KeyAction.Up) startVoice(api, incoming, scope)
            return
        }
        val key = FireTvKey.of(message.keyCode) ?: return
        when {
            // Not to be held: each of its repeats would switch once more
            key == FireTvKey.Power -> if (action != KeyAction.Up) request(api) { key(powerKey, Press.Once) }
            key == FireTvKey.Mute -> if (action != KeyAction.Up) request(api) { key(key, Press.Once) }
            action == KeyAction.Press -> request(api) { key(key, Press.Once) }
            key == FireTvKey.VolumeUp || key == FireTvKey.VolumeDown -> if (action == KeyAction.Down) {
                // The answer takes as long as a step of the volume does, so even a tap would be two of them if it was held
                request(api) { key(key, Press.Once) }
                pressed = key to now() + HOLD_AFTER
            } else {
                pressed = null
                if (key in held) letGo(api, key)
            }
            action == KeyAction.Down -> holdDown(api, key)
            else -> letGo(api, key)
        }
        askKeyboardSoon()
    }

    private fun holdDown(api: FireTvApi, key: FireTvKey) {
        held += key
        request(api) { key(key, Press.Down) }
    }

    private fun letGo(api: FireTvApi, key: FireTvKey) {
        request(api) { key(key, Press.Up) }
        held -= key
    }

    /** For old TVs only, which take one character at a time. */
    private fun insert(api: FireTvApi, text: String) {
        var rest = text
        while (rest.isNotEmpty()) {
            val end = rest.offsetByCodePoints(0, 1)
            request(api) { post("/v1/FireTV/text", Json.write("text", rest.substring(0, end))) }
            rest = rest.substring(end)
            // Only that is sent again if the connection breaks now
            current = PhoneMessage.InsertText(rest)
        }
    }

    /** A key is what opens and closes the TV's keyboard, most of the time. */
    private fun askKeyboardSoon() {
        nextQuestion = minOf(nextQuestion, now() + QUESTION_AFTER_KEY)
    }

    private suspend fun askKeyboard(api: FireTvApi, incoming: SendChannel<TvMessage>) {
        nextQuestion = now() + QUESTION_PAUSE
        val answer = request(api) { get("/v1/FireTV/keyboard") }
        val about = Json.read(answer.body)
        when {
            // What it calls the text is the field's hint. The text itself it doesn't tell.
            answer.isOk -> setKeyboard(if (about["state"] in SHOWN) Keyboard.Shown else Keyboard.Hidden, about["text"].orEmpty(), incoming)
            answer.status in 400..499 -> setKeyboard(Keyboard.Untold, "", incoming)
        }
    }

    private suspend fun setKeyboard(now: Keyboard, newHint: String, incoming: SendChannel<TvMessage>) {
        // It stays for the next field of a form. That's another one if its hint is, or if it has none and the phone went on.
        val same = now == keyboard && (now != Keyboard.Shown || newHint == hint && !(wentOn && newHint.isEmpty()))
        keyboard = now
        hint = newHint
        wentOn = false
        if (same) return
        incoming.send(
            if (now == Keyboard.Hidden) {
                TvMessage.FieldLeft
            } else {
                TvMessage.FieldFocused(
                    ++fields, textId = 0, if (now == Keyboard.Shown) UNKNOWN_TEXT else 0, imeOptions = 0, newHint, packageName = "", text = "",
                )
            },
        )
    }

    /** Alexa listens on a connection of its own. The controller starts to record once it's told that she does. */
    private suspend fun startVoice(api: FireTvApi, incoming: SendChannel<TvMessage>, scope: CoroutineScope) {
        endVoice(api)
        val session = ++voices
        // It fails while one goes on that a lost connection couldn't stop
        if (!voiceCommand(api, "start") && !(voiceCommand(api, "stop") && voiceCommand(api, "start"))) {
            incoming.send(TvMessage.VoiceStopped(session))
            return
        }
        val voice = Voice(session)
        this.voice = voice
        voice.job = scope.launch {
            try {
                withTlsConnection(sockets, tv.host, ports.voice, identity = null, paired.certificate, ANSWER_TIMEOUT, maker) { connection ->
                    VoiceSocket(connection.socket, fireTvHeaders(tv.host, ports.voice, paired.token))
                        .stream(voice.samples) { incoming.send(TvMessage.VoiceRequested(session)) }
                }
            } catch (e: IOException) {
                // As if the TV had closed it
            }
            if (!voice.endedHere) {
                incoming.send(TvMessage.VoiceStopped(session))
                // The controller only answers that when it has started to record, and Alexa listens until she's told
                send(PhoneMessage.VoiceEnd(session))
            }
        }
    }

    private suspend fun endVoice(api: FireTvApi) {
        val voice = voice ?: return
        voice.end()
        // The last words may still be on their way
        withTimeoutOrNull(VOICE_ENDS_WITHIN) { voice.job?.join() } ?: voice.job?.cancelAndJoin()
        this.voice = null
        voiceCommand(api, "stop")
    }

    private fun voiceCommand(api: FireTvApi, action: String) = request(api) { post("/v1/FireTV/voiceCommand?action=$action") }.isOk

    private fun featuresOf(about: Map<String, String>): Int {
        // "MaybeSupported" is what most sticks say: whether the TV set listens to them over HDMI is for the user to see
        val volume = about["isVolumeControlsSupported"] == "true" || about["volumeCapabilityLevelOfSupport"].let { it != null && it != NOT_SUPPORTED }
        val ringable = (about["ringableRemoteCount"]?.toIntOrNull() ?: 0) > 0
        return FEATURES or (if (volume) Feature.VOLUME else 0) or (if (ringable) Feature.FIND_REMOTE else 0)
    }

    /** A refusal is either for this request or for the phone, which the TV has forgotten then. */
    private inline fun request(api: FireTvApi, send: FireTvApi.() -> HttpAnswer): HttpAnswer {
        val answer = api.send()
        if (answer.status in REFUSED) checkPaired(api)
        return answer
    }

    private fun now() = System.nanoTime() / 1_000_000

    private companion object {
        const val FEATURES = Feature.KEYS or Feature.TEXT or Feature.VOICE or Feature.POWER
        const val NOT_SUPPORTED = "NotSupported"
        const val KEYCODE_SEARCH = 84

        /** The keyboard's states when it's there. The second one is for a field with a text, unless it's a password. */
        val SHOWN = setOf("visible", "text")

        /** Text without corrections, as EditorInfo has it: it may be a password, which the TV doesn't tell. */
        const val UNKNOWN_TEXT = 0x80001
        val REFUSED = setOf(401, 403)
        const val ANSWER_TIMEOUT = 5_000

        /** The TV ends a connection that was idle for 5 seconds. */
        const val QUESTION_PAUSE = 2_000L
        const val QUESTION_AFTER_KEY = 500L
        const val HOLD_AFTER = 400L
        const val VOICE_ENDS_WITHIN = 2_000L
        const val REST_CHECK = 5_000L

        /** Two questions' time. Where no search gets through, the notification would show each longer wait. */
        const val ANNOUNCED_WITHIN = 800L
        const val WAKE_TIMEOUT = 6_000L
        const val WAKE_STEP = 200L
    }
}
