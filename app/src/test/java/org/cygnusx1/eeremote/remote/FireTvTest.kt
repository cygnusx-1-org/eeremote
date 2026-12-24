package org.cygnusx1.eeremote.remote

import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.cygnusx1.eeremote.faketv.FakeFireTv
import org.cygnusx1.eeremote.protocol.DeviceInfo
import org.cygnusx1.eeremote.protocol.Feature
import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.KeyAction
import org.cygnusx1.eeremote.protocol.TvKind
import org.cygnusx1.eeremote.protocol.firetv.FireTvPorts
import org.cygnusx1.eeremote.protocol.firetv.FireTvProtocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The whole remote, over real connections to a [FakeFireTv]. */
class FireTvTest {
    private val tv = FakeFireTv()
    private val found = FoundTv("Bedroom", "127.0.0.1", tv.port, TvKind.FireTv)
    private val store = MemoryStore()
    private val network = MutableStateFlow(listOf(found))
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val controller = RemoteController(
        scope, store, { Socket() }, DeviceInfo("Pixel", "Google", "16", "org.cygnusx1.eeremote", "1"),
        microphone = {
            flow {
                repeat(20) { emit(ByteArray(200) { index -> if (index % 2 == 1) 0x10 else 0 }) }
                awaitCancellation()
            }
        },
        loadIdentity = { error("Not for a Fire TV") }, tvs = { network },
        fireTv = FireTvProtocol({ Socket() }, "Google Pixel", FireTvPorts(tv.wakePort, tv.voicePort), tv.certificate),
    )

    @Before
    fun open() = test { ui { onShown() } }

    @After
    fun close() {
        scope.cancel()
        tv.close()
        main.close()
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    private suspend fun ui(action: RemoteController.() -> Unit) = withContext(main) { controller.action() }

    private suspend fun waitFor(what: (RemoteState) -> Boolean): RemoteState = controller.state.first(what)

    private fun nextCode(): String = tv.codes.poll(10, TimeUnit.SECONDS) ?: error("No code")

    private fun received(count: Int) = List(count) { tv.received.poll(10, TimeUnit.SECONDS) ?: error("The TV got nothing more") }

    /** Leaves nothing in [received]. */
    private suspend fun pair() {
        ui { connect(found) }
        waitFor { it.link is Link.NeedsCode }
        val code = nextCode()
        ui { submitCode(code) }
        waitFor { it.connected }
        assertEquals(listOf("wake", "code for Google Pixel"), received(2))
    }

    /** Comes back to a TV that has rested meanwhile. */
    private suspend fun restAndReturn() {
        ui { onHidden() }
        waitFor { it.link == Link.Off() }
        tv.rest()
        ui { onShown() }
        waitFor { it.connected }
    }

    @Test
    fun `pairs, connects and sends keys`() = test {
        pair()
        assertEquals(found, store.lastTv)
        val state = waitFor { it.can(Feature.VOLUME) }
        assertTrue(state.can(Feature.KEYS) && state.can(Feature.TEXT) && state.can(Feature.VOICE))
        assertFalse(state.can(Feature.FIND_REMOTE) || state.screenOn || state.muted)
        // Play or pause, and Menu, but not Rewind, which it has no request for
        assertEquals(listOf(true, true, false), listOf(85, 82, 89).map(state::takes))
        ui {
            key(19, KeyAction.Down)
            key(19, KeyAction.Up)
            key(23, KeyAction.Press)
            key(85, KeyAction.Press)
            key(164, KeyAction.Down)
            key(164, KeyAction.Up)
            key(26, KeyAction.Down)
            key(26, KeyAction.Up)
        }
        assertEquals(listOf("key dpad_up keyDown", "key dpad_up keyUp", "key select", "play", "key mute", "key power"), received(6))
    }

    @Test
    fun `offers what the TV has`() = test {
        tv.about = """{"isVolumeControlsSupported":false,"powerCapabilityLevelOfSupport":"NotSupported","ringableRemoteCount":1,
            "volumeCapabilityLevelOfSupport":"NotSupported"}"""
        pair()
        assertFalse(waitFor { it.can(Feature.FIND_REMOTE) }.can(Feature.VOLUME))
        ui {
            findRemote(true)
            findRemote(false)
            key(26, KeyAction.Press)
        }
        assertEquals(listOf("ring", "key sleep"), received(2))
    }

    @Test
    fun `a wrong code asks for the TV's next one`() = test {
        ui { connect(found) }
        waitFor { it.link is Link.NeedsCode }
        val wrong = "%04d".format((nextCode().toInt() + 1) % 10_000)
        ui { submitCode(wrong) }
        waitFor { it.link == Link.NeedsCode(wrongCode = true) }
        val next = nextCode()
        ui { submitCode(next) }
        waitFor { it.connected }
    }

    @Test
    fun `cancelling takes the code off the TV`() = test {
        ui { connect(found) }
        waitFor { it.link is Link.NeedsCode }
        ui { disconnect() }
        assertEquals("code hidden", received(3).last())
        assertNull(store.pairingOf(found))
    }

    @Test
    fun `a volume key steps once when tapped, and goes on when held`() = test {
        pair()
        ui {
            key(24, KeyAction.Down)
            key(24, KeyAction.Up)
            key(25, KeyAction.Down)
        }
        assertEquals(listOf("key volume_up", "key volume_down", "key volume_down keyDown"), received(3))
        ui { key(25, KeyAction.Up) }
        assertEquals(listOf("key volume_down keyUp"), received(1))
    }

    @Test
    fun `a TV at rest counts as connected, and only a key wakes it`() = test {
        pair()
        restAndReturn()
        assertTrue(controller.state.value.can(Feature.KEYS))
        ui { key(20, KeyAction.Up) }
        delay(500)
        assertTrue(tv.received.isEmpty())
        ui {
            press(20, Feature.KEYS)
            press(4, Feature.KEYS)
        }
        assertEquals(listOf("wake", "key dpad_down", "key back"), received(3))
    }

    @Test
    fun `the power key only wakes a TV at rest, which would go off again`() = test {
        pair()
        restAndReturn()
        ui {
            key(26, KeyAction.Down)
            key(26, KeyAction.Up)
            key(3, KeyAction.Press)
        }
        assertEquals(listOf("wake", "key home"), received(2))
    }

    @Test
    fun `the end of an idle connection isn't noticed, and loses no key`() = test {
        pair()
        repeat(3) {
            tv.drop()
            ui { key(22, KeyAction.Press) }
            assertEquals(listOf("key dpad_right"), received(1))
        }
        assertTrue(controller.state.value.connected)
    }

    @Test
    fun `lets go of a key that was down when the connection broke`() = test {
        pair()
        ui { key(22, KeyAction.Down) }
        assertEquals(listOf("key dpad_right keyDown"), received(1))
        tv.drop()
        assertEquals(listOf("key dpad_right keyUp"), received(1))
    }

    @Test
    fun `a volume key let go while the TV rests doesn't go on later`() = test {
        pair()
        ui { key(24, KeyAction.Down) }
        assertEquals(listOf("key volume_up"), received(1))
        tv.rest()
        ui { key(24, KeyAction.Up) }
        delay(500)
        ui { key(4, KeyAction.Press) }
        assertEquals(listOf("wake", "key back"), received(2))
        delay(600)
        assertTrue(tv.received.isEmpty())
    }

    @Test
    fun `tells when the TV is gone`() = test {
        pair()
        tv.close()
        assertEquals(Failure.Reason.Refused, (waitFor { (it.link as? Link.Connecting)?.failure != null }.link as Link.Connecting).failure?.reason)
    }

    @Test
    fun `asks for a new code when the TV forgot the phone, once the app is there`() = test {
        pair()
        ui {
            onControlsShown(Controls.Notification)
            onHidden()
        }
        tv.forget()
        waitFor { it.link == Link.Connecting() }
        delay(500)
        assertTrue(tv.codes.isEmpty())
        ui { onShown() }
        waitFor { it.link is Link.NeedsCode }
        val code = nextCode()
        ui { submitCode(code) }
        waitFor { it.connected }
    }

    @Test
    fun `another TV at its address gets nothing, not even the token`() = test {
        pair()
        ui { disconnect() }
        FakeFireTv().use { other ->
            network.value = listOf(found)
            ui { connect(found.copy(port = other.port)) }
            waitFor { it.connected }
            assertEquals(found, store.lastTv)
            assertTrue(other.received.isEmpty())
        }
    }

    @Test
    fun `opens the keyboard with the TV's, and types whole texts`() = test {
        pair()
        assertNull(controller.state.value.field)
        tv.openKeyboard("Search")
        val field = waitFor { it.typing }.field!!
        assertTrue(field.known)
        assertEquals("Search", field.hint)
        ui { setText("electric") }
        ui { setText("electric \"eel\"") }
        ui { performTextAction() }
        assertEquals(listOf("text electric", "text electric \"eel\"", "play"), received(3))
        delay(2_500)
        assertEquals(field.number, controller.state.value.field?.number)
        assertEquals("electric \"eel\"", controller.state.value.field?.text)
        tv.closeKeyboard()
        waitFor { it.field == null && !it.typing }
    }

    @Test
    fun `a form's next field starts empty, with or without a hint`() = test {
        pair()
        tv.openKeyboard("Name")
        val name = waitFor { it.typing }.field!!
        ui { setText("eel") }
        tv.openKeyboard("Password")
        val password = waitFor { it.field?.hint == "Password" }.field!!
        assertTrue(password.number != name.number && password.text.isEmpty())
        tv.openKeyboard("")
        val untitled = waitFor { it.field?.hint == "" }.field!!
        ui { setText("one") }
        ui { performTextAction() }
        assertEquals("", waitFor { it.field?.number != untitled.number }.field?.text)
        assertTrue(controller.state.value.typing)
    }

    @Test
    fun `an old TV is only offered the keyboard, and gets one character at a time`() = test {
        tv.old = true
        pair()
        assertFalse(waitFor { it.field != null }.typing)
        ui {
            setTyping(true)
            setText("a😀")
            setText("a")
        }
        assertEquals(listOf("insert a", "insert 😀", "key backspace"), received(3))
        assertNotNull(controller.state.value.field)
    }

    @Test
    fun `streams the microphone to the voice connection until the second tap`() = test {
        pair()
        ui { toggleVoice() }
        waitFor { (it.voice as? Voice.Recording)?.let { voice -> voice.level > 0.5f } == true }
        assertEquals(listOf("voice start", "voice 1400 16"), received(2))
        ui { toggleVoice() }
        val rest = generateSequence { received(1).single() }.takeWhile { it != "voice stop" }.toList()
        assertEquals("voice closed 1000", rest.last())
        assertEquals(20 * 200, 1400 + rest.dropLast(1).sumOf { it.split(" ")[1].toInt() })
        waitFor { it.voice == Voice.Off }
    }

    @Test
    fun `a recording that a lost phone has left open is ended for the next one`() = test {
        pair()
        ui { toggleVoice() }
        waitFor { it.voice is Voice.Recording }
        ui { connect(found) }
        waitFor { it.connected }
        ui { toggleVoice() }
        waitFor { it.voice is Voice.Recording }
        val commands = generateSequence { received(1).single() }.filter { it == "voice start" || it == "voice stop" }
        assertEquals(listOf("voice start", "voice stop", "voice start"), commands.take(3).toList())
    }

    @Test
    fun `a TV that has heard enough ends the recording`() = test {
        pair()
        ui { toggleVoice() }
        waitFor { it.voice is Voice.Recording }
        tv.endVoice()
        waitFor { it.voice == Voice.Off }
        while (received(1).single() != "voice stop") Unit
        // And the next one isn't ended by it
        ui { toggleVoice() }
        waitFor { it.voice is Voice.Recording }
    }
}
