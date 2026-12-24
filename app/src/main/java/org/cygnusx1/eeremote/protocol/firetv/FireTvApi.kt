package org.cygnusx1.eeremote.protocol.firetv

import java.io.IOException
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocket
import org.cygnusx1.eeremote.protocol.SocketMaker

/** Where a Fire TV listens. These are the same on every one: only a stand-in for tests has others. */
class FireTvPorts(val wake: Int = 8009, val voice: Int = 9090) {
    companion object {
        const val REMOTE = 8080
    }
}

/** The headers of every request. The key is the same in every copy of Amazon's app, and no secret. */
internal fun fireTvHeaders(host: String, port: Int, token: String?) = buildMap {
    put("Host", "$host:$port")
    put("x-api-key", "0987654321")
    if (token != null) put("x-client-token", token)
}

/**
 * The requests of Amazon's remote service, one after the other on one connection: see docs/PROTOCOL-FIRETV.md.
 *
 * @param token what the TV knows the phone by, or null while pairing
 */
internal class FireTvApi(private val socket: SSLSocket, private val host: String, private val port: Int, private val token: String?) {
    private val input = socket.inputStream.buffered()

    fun get(path: String) = request("GET", path, null)

    /** @param body JSON, or nothing */
    fun post(path: String, body: String = "") = request("POST", path, body)

    /** Presses a key, or holds it until it's let go. */
    fun key(key: FireTvKey, press: Press) = post(
        key.path,
        when {
            press == Press.Once -> ""
            key.isMedia -> """{"keyAction":{"keyActionType":"${press.text}"}}"""
            else -> """{"keyActionType":"${press.text}"}"""
        },
    )

    private fun request(method: String, path: String, body: String?): HttpAnswer {
        val headers = fireTvHeaders(host, port, token) + ("Content-Type" to "application/json; charset=utf-8")
        Http.write(socket.outputStream, method, path, headers, body?.toByteArray())
        return Http.readAnswer(input)
    }

    /** [Once] is a short press in one request. The TV repeats a key that is [Down] until it's [Up]. */
    enum class Press(val text: String) { Once(""), Down("keyDown"), Up("keyUp") }
}

/** The keys a phone's remote has, with their numbers in Android's KeyEvent. */
internal enum class FireTvKey(val code: Int, action: String, val isMedia: Boolean = false) {
    Home(3, "home"),
    Back(4, "back"),
    Up(19, "dpad_up"),
    Down(20, "dpad_down"),
    Left(21, "dpad_left"),
    Right(22, "dpad_right"),
    Select(23, "select"),
    VolumeUp(24, "volume_up"),
    VolumeDown(25, "volume_down"),
    Power(26, "power"),
    Backspace(67, "backspace"),
    Menu(82, "menu"),
    PlayPause(85, "play", isMedia = true),
    Mute(164, "mute"),
    Sleep(223, "sleep"),
    ;

    val path = (if (isMedia) "/v1/media" else "/v1/FireTV") + "?action=$action"

    companion object {
        fun of(code: Int) = entries.find { it.code == code }
    }
}

/**
 * DIAL, by which a Fire TV starts its apps. The remote service is one of them: it ends when nobody has used it for a while, and
 * its port is closed then.
 */
internal class Dial(private val sockets: SocketMaker, private val host: String, private val port: Int) {
    /** Whether that's a Fire TV with a remote service, running or not. Asking doesn't wake the TV. */
    fun isThere(): Boolean = try {
        request("GET") in 200..299
    } catch (e: IOException) {
        false
    }

    /** Starts the remote service, which takes about a second. It also wakes a sleeping TV, and that switches on the TV set. */
    fun wake() {
        val status = request("POST")
        if (status !in 200..299) throw IOException("The TV doesn't start its remote service: $status")
    }

    private fun request(method: String): Int = sockets.create().use { socket ->
        socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT)
        socket.soTimeout = ANSWER_TIMEOUT
        val headers = mapOf("Host" to "$host:$port", "Content-Type" to "text/plain", "Connection" to "close")
        Http.write(socket.getOutputStream(), method, "/apps/FireTVRemote", headers, if (method == "POST") ByteArray(0) else null)
        Http.readHead(socket.getInputStream().buffered()).first
    }

    private companion object {
        const val CONNECT_TIMEOUT = 2_000
        const val ANSWER_TIMEOUT = 5_000
    }
}
