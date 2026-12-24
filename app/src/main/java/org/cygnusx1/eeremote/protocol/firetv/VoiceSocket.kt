package org.cygnusx1.eeremote.protocol.firetv

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import kotlin.experimental.xor
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** The WebSocket that takes the voice for Alexa: samples as they are, in binary messages of any length. */
internal class VoiceSocket(private val socket: Socket, private val headers: Map<String, String>) {
    private val input = socket.getInputStream().buffered()

    /**
     * Sends the [samples] until they're closed, or closes them when the TV has heard enough. Closes the socket.
     *
     * @param onReady called once the TV listens
     */
    suspend fun stream(samples: Channel<ByteArray>, onReady: suspend () -> Unit) = coroutineScope {
        open()
        onReady()
        launch {
            try {
                listen()
            } catch (e: Exception) {
                // Closed, by either side. Where that's done while it reads, old versions of Android don't make it an IOException.
            } finally {
                samples.close()
            }
        }
        try {
            val message = ByteArrayOutputStream()
            for (some in samples) {
                message.write(some, 0, some.size)
                if (message.size() >= MESSAGE_SIZE) {
                    send(BINARY, message.toByteArray())
                    message.reset()
                }
            }
            if (message.size() > 0) send(BINARY, message.toByteArray())
            send(CLOSE, byteArrayOf((CLOSED_NORMALLY shr 8).toByte(), CLOSED_NORMALLY.toByte()))
        } finally {
            // The TV may not answer that, and the listening above ends only with the socket
            socket.close()
        }
    }

    private fun open() {
        val upgrade = mapOf(
            "Connection" to "Upgrade", "Upgrade" to "websocket", "Sec-WebSocket-Version" to "13",
            "Sec-WebSocket-Key" to Base64.Default.encode(Random.nextBytes(16)),
        )
        Http.write(socket.getOutputStream(), "GET", "/", headers + upgrade, null)
        val (status, _) = Http.readHead(input)
        if (status != SWITCHING_PROTOCOLS) throw IOException("The TV doesn't take the voice: $status")
        // From here on it has nothing to say until it's heard enough
        socket.soTimeout = 0
    }

    /** Until the TV closes it. */
    private fun listen() {
        while (true) {
            val type = input.next() and 0x0F
            var length = (input.next() and 0x7F).toLong()
            val more = if (length == 126L) 2 else if (length == 127L) 8 else 0
            if (more > 0) length = (1..more).fold(0L) { value, _ -> (value shl 8) or input.next().toLong() }
            if (length !in 0..LONGEST_MESSAGE) throw IOException("A message of $length bytes")
            val content = ByteArray(length.toInt()) { input.next().toByte() }
            if (type == CLOSE) return
            if (type == PING) send(PONG, content)
        }
    }

    private fun InputStream.next(): Int = read().also { if (it < 0) throw EOFException("The TV left") }

    /** The phone has to mask what it sends. */
    @Synchronized
    private fun send(type: Int, content: ByteArray) {
        val frame = ByteArrayOutputStream()
        frame.write(LAST_FRAME or type)
        if (content.size < 126) {
            frame.write(MASKED or content.size)
        } else {
            frame.write(MASKED or 126)
            frame.write(content.size shr 8)
            frame.write(content.size)
        }
        val mask = Random.nextBytes(4)
        frame.write(mask, 0, mask.size)
        for (index in content.indices) frame.write((content[index] xor mask[index % 4]).toInt())
        socket.getOutputStream().run {
            write(frame.toByteArray())
            flush()
        }
    }

    private companion object {
        const val SWITCHING_PROTOCOLS = 101
        const val LAST_FRAME = 0x80
        const val MASKED = 0x80
        const val BINARY = 2
        const val CLOSE = 8
        const val PING = 9
        const val PONG = 10
        const val CLOSED_NORMALLY = 1000

        /** 40 ms, the smallest that Alexa itself records at once */
        const val MESSAGE_SIZE = 1_280
        const val LONGEST_MESSAGE = 65_535L
    }
}
