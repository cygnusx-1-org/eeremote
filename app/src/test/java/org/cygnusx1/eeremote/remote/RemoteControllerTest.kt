package org.cygnusx1.eeremote.remote

import java.net.Socket
import java.security.cert.X509Certificate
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
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.cygnusx1.eeremote.faketv.FakeTv
import org.cygnusx1.eeremote.protocol.ClientIdentity
import org.cygnusx1.eeremote.protocol.DeviceInfo
import org.cygnusx1.eeremote.protocol.Feature
import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.KeyAction
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The whole remote, over real connections to a [FakeTv]. */
class RemoteControllerTest {
    private val tv = FakeTv(0, false)
    private val found = FoundTv("Living Room", "127.0.0.1", tv.port)
    private val store = MemoryStore()
    private val network = MutableStateFlow(listOf(found))
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val controller = newController()

    private fun newController(isInLocalNetwork: () -> Boolean = { true }) = RemoteController(
        scope, store, { Socket() }, DeviceInfo("Pixel", "Google", "16", "org.cygnusx1.eeremote", "1"),
        microphone = {
            flow {
                repeat(20) { emit(ByteArray(200) { index -> if (index % 2 == 1) 0x10 else 0 }) }
                awaitCancellation()
            }
        },
        loadIdentity = { IDENTITY }, tvs = { network }, isInLocalNetwork = isInLocalNetwork,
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

    private fun received(): String = tv.received.poll(10, TimeUnit.SECONDS) ?: error("The TV got nothing")

    private suspend fun pair() {
        ui { connect(found) }
        waitFor { it.link is Link.NeedsCode }
        val code = nextCode()
        ui { submitCode(code) }
        connected()
    }

    /** The TV has answered everything a new connection asks, and what it received up to here is gone. */
    private suspend fun connected() {
        waitFor { it.connected }
        while (received() != "active ${Feature.USED}") Unit
    }

    @Test
    fun `pairs, connects and sends keys`() = test {
        pair()
        assertEquals(found, store.lastTv)
        assertTrue(controller.state.value.can(Feature.FIND_REMOTE))
        assertTrue(controller.state.value.takes(89))
        ui {
            key(19, KeyAction.Down)
            key(19, KeyAction.Up)
            key(164, KeyAction.Press)
            findRemote(true)
        }
        assertEquals(listOf("key 19 1", "key 19 2", "key 164 3", "find 1"), List(4) { received() })
        waitFor { it.muted }
    }

    @Test
    fun `a wrong code asks for the TV's next one`() = test {
        ui { connect(found) }
        assertEquals(Link.NeedsCode(wrongCode = false), waitFor { it.link is Link.NeedsCode }.link)
        val code = nextCode()
        ui { submitCode("%02x".format(code.take(2).toInt(16) xor 1) + code.drop(2)) }
        waitFor { it.link == Link.NeedsCode(wrongCode = true) }
        val next = nextCode()
        ui { submitCode(next.lowercase()) }
        connected()
    }

    @Test
    fun `a code whose typo only the TV can see is a wrong code too`() = test {
        ui { connect(found) }
        waitFor { it.link is Link.NeedsCode }
        // Another one of the codes that pass the phone's check
        val secret = nextCode()
        val passing = codesPassingTheCheck().first { it != secret }
        ui { submitCode(passing) }
        waitFor { it.link == Link.NeedsCode(wrongCode = true) }
    }

    private fun codesPassingTheCheck(): Sequence<String> {
        val certificate = Class.forName("org.cygnusx1.eeremote.faketv.FakeTv").getDeclaredField("mCertificate")
            .apply { isAccessible = true }.get(tv) as X509Certificate
        return generateSequence(0) { it + 1 }.map { "%06X".format(it) }
            .filter { org.cygnusx1.eeremote.protocol.Pairing.secretFor(it, IDENTITY.certificate, certificate) != null }
    }

    @Test
    fun `dismissing the code on the TV ends it`() = test {
        ui { connect(found) }
        waitFor { it.link is Link.NeedsCode }
        nextCode()
        tv.endPairing()
        waitFor { it.link == Link.Off(pairingEnded = true) }
        assertNull(store.lastTv)
        ui { connect(found) }
        waitFor { it.link is Link.NeedsCode }
    }

    @Test
    fun `comes back after a dropped connection, without a code`() = test {
        pair()
        tv.drop()
        waitFor { it.link is Link.Connecting }
        connected()
        assertTrue(tv.codes.isEmpty())
    }

    @Test
    fun `asks for a new code when the TV forgot the phone`() = test {
        pair()
        tv.unpair()
        tv.drop()
        waitFor { it.link is Link.NeedsCode }
        val code = nextCode()
        ui { submitCode(code) }
        connected()
    }

    @Test
    fun `another TV under the paired one's name isn't trusted`() = test {
        pair()
        FakeTv(0, false).use { impostor ->
            network.value = listOf(found.copy(port = impostor.port))
            ui { connect(found.copy(port = impostor.port)) }
            waitFor { it.link is Link.NeedsCode }
            assertTrue(impostor.received.isEmpty())
        }
    }

    @Test
    fun `finds the paired TV at its new address`() = test {
        pair()
        ui { disconnect() }
        val old = found.copy(port = FakeTv(0, false).use { it.port })
        ui { connect(old) }
        connected()
        assertEquals(found, store.lastTv)
    }

    @Test
    fun `tells why it can't connect`() = test {
        val nobody = found.copy(name = "Nobody", port = FakeTv(0, false).use { it.port })
        ui { connect(nobody) }
        val failure = controller.state.mapNotNull { (it.link as? Link.Connecting)?.failure }.first()
        assertEquals(Failure(Failure.Reason.Refused, "127.0.0.1"), failure)
    }

    @Test
    fun `puts it down to the phone when that's in no local network`() = test {
        val away = newController(isInLocalNetwork = { false })
        val nobody = found.copy(name = "Nobody", port = FakeTv(0, false).use { it.port })
        withContext(main) {
            away.onShown()
            away.connect(nobody)
        }
        val failure = away.state.mapNotNull { (it.link as? Link.Connecting)?.failure }.first()
        assertEquals(Failure(Failure.Reason.NotOnWifi, "127.0.0.1"), failure)
    }

    @Test
    fun `a TV that can be reached is, whatever the phone says about its network`() = test {
        val hotspot = newController(isInLocalNetwork = { false })
        pair()
        ui { disconnect() }
        withContext(main) { hotspot.connect(found) }
        hotspot.state.first { it.connected }
    }

    @Test
    fun `reconnects to the last TV when the app is shown`() = test {
        pair()
        ui { onHidden() }
        ui { onShown() }
        delay(200)
        assertTrue(controller.state.value.connected)
        ui { disconnect() }
        ui { onShown() }
        assertEquals(Link.Off(), controller.state.value.link)
        store.lastTv = found
        ui { onShown() }
        connected()
        assertTrue(tv.codes.isEmpty())
    }

    @Test
    fun `stays connected for the controls outside the app, until they go too`() = test {
        pair()
        ui {
            onControlsShown(Controls.Notification)
            onHidden()
        }
        delay(5_500)
        assertTrue(controller.state.value.connected)
        ui { press(85, Feature.KEYS) }
        assertEquals("key 85 3", received())
        ui { onControlsHidden(Controls.Notification) }
        waitFor { it.link == Link.Off() }
        assertEquals(found, store.lastTv)
    }

    @Test
    fun `stays connected for the notification when the tile goes`() = test {
        pair()
        ui {
            onControlsShown(Controls.Notification)
            onControlsShown(Controls.Tile)
            onHidden()
            onControlsHidden(Controls.Tile)
        }
        delay(5_500)
        assertTrue(controller.state.value.connected)
        ui { onControlsHidden(Controls.Notification) }
        waitFor { it.link == Link.Off() }
    }

    @Test
    fun `the tile's key works without the app ever having been open`() = test {
        pair()
        ui { disconnect() }
        store.lastTv = found
        val started = newController()
        withContext(main) {
            started.onControlsShown(Controls.Tile)
            started.press(26, Feature.KEYS)
        }
        while (received() != "active ${Feature.USED}") Unit
        assertEquals("key 26 3", received())
        withContext(main) { started.onControlsHidden(Controls.Tile) }
        started.state.first { it.link == Link.Off() }
    }

    @Test
    fun `the tile doesn't put a code on the TV`() = test {
        store.lastTv = found
        val started = newController()
        withContext(main) { started.onControlsShown(Controls.Tile) }
        delay(1_000)
        assertEquals(Link.Connecting(), started.state.value.link)
        assertTrue(tv.codes.isEmpty())
    }

    @Test
    fun `the app stays connected when the controls go`() = test {
        pair()
        ui { onControlsShown(Controls.Notification) }
        ui { onControlsHidden(Controls.Notification) }
        delay(5_500)
        assertTrue(controller.state.value.connected)
    }

    @Test
    fun `keys pressed before the connection is back are sent in order, those the TV can't do aren't`() = test {
        pair()
        tv.drop()
        waitFor { !it.connected }
        ui {
            press(24, Feature.VOLUME)
            press(1, 1 shl 30)
            press(85, Feature.KEYS)
        }
        connected()
        assertEquals(listOf("key 24 3", "key 85 3"), List(2) { received() })
    }

    @Test
    fun `a key pressed too long before the connection, or for another TV, isn't sent`() = test {
        pair()
        val old = found.copy(port = FakeTv(0, false).use { it.port })
        network.value = emptyList()
        ui { connect(old) }
        ui { press(26, Feature.KEYS) }
        ui { connect(found) }
        connected()
        ui { key(4, KeyAction.Press) }
        assertEquals("key 4 3", received())
        ui { connect(old) }
        ui { press(26, Feature.KEYS) }
        delay(3_200)
        network.value = listOf(found)
        connected()
        ui { key(3, KeyAction.Press) }
        assertEquals("key 3 3", received())
    }

    @Test
    fun `the controls outside the app don't put a code on the TV, only the app does`() = test {
        store.lastTv = found
        ui {
            onHidden()
            onControlsShown(Controls.Notification)
        }
        delay(1_000)
        assertEquals(Link.Connecting(), controller.state.value.link)
        assertTrue(tv.codes.isEmpty())
        ui { onShown() }
        waitFor { it.link is Link.NeedsCode }
    }

    @Test
    fun `types into the TV's field`() = test {
        pair()
        tv.focusField(1, "Search", "")
        val field = waitFor { it.field != null }.field!!
        assertEquals("Search", field.hint)
        assertTrue(controller.state.value.typing)
        ui { setText("electric") }
        ui { setText("electric eel") }
        ui { performTextAction() }
        assertEquals(listOf("text electric", "text electric eel", "action 3"), List(3) { received() })
        delay(200)
        assertEquals("electric eel", controller.state.value.field?.text)
        tv.changeText("electric eels")
        waitFor { it.field?.text == "electric eels" }
        tv.focusUnknown("com.google.android.apps.tv.launcherx")
        waitFor { it.field == null && !it.typing }
    }

    @Test
    fun `sends again what the TV dropped, and only then searches for it`() = test {
        pair()
        tv.strict = true
        tv.focusField(1, "Search", "")
        waitFor { it.field != null }
        ui { for (length in 1..4) setText("kodi".take(length)) }
        assertEquals(listOf("text k", "dropped", "dropped", "dropped"), List(4) { received() })
        delay(200)
        ui { performTextAction() }
        assertEquals(listOf("text kodi", "action 3"), List(2) { received() })
        assertEquals("kodi", controller.state.value.field?.text)
    }

    @Test
    fun `the keyboard stays closed until another field, and is only offered for an unknown one`() = test {
        pair()
        tv.focusField(1, "Name", "")
        waitFor { it.typing }
        ui { setTyping(false) }
        tv.changeText("typed on the TV")
        waitFor { it.field?.text == "typed on the TV" }
        assertEquals(false, controller.state.value.typing)
        tv.focusField(1, "Street", "")
        waitFor { it.typing && it.field?.hint == "Street" }
        tv.focusUnknown("com.example.player")
        assertEquals(false, waitFor { it.field?.known == false }.typing)
        ui {
            setTyping(true)
            setText("a")
        }
        assertEquals("text a", received())
        ui { key(20, KeyAction.Press) }
        assertEquals("", controller.state.value.field?.text)
    }

    @Test
    fun `streams the microphone from the search key to the second tap`() = test {
        pair()
        ui { toggleVoice() }
        assertEquals(listOf("key 84 3", "voice begin", "voice 200"), List(3) { received() })
        waitFor { (it.voice as? Voice.Recording)?.let { voice -> voice.level > 0.5f } == true }
        ui { toggleVoice() }
        while (received() != "voice end") Unit
        waitFor { it.voice == Voice.Off }
    }

    @Test
    fun `a TV that stops the voice search ends the recording`() = test {
        pair()
        ui { toggleVoice() }
        waitFor { it.voice is Voice.Recording }
        tv.stopVoice()
        waitFor { it.voice == Voice.Off }
        while (received() != "voice end") Unit
    }

    @Test
    fun `never records when the user didn't ask`() = test {
        pair()
        ui { key(84, KeyAction.Press) }
        assertEquals(listOf("key 84 3", "voice end"), List(2) { received() })
        assertEquals(Voice.Off, controller.state.value.voice)
    }

    private companion object {
        val IDENTITY = ClientIdentity.create("test")
    }
}
