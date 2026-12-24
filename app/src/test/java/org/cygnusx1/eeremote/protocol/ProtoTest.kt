package org.cygnusx1.eeremote.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProtoTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `writes a key as Google's remote does`() {
        assertEquals("520408131001", hex(AndroidTvMessage.of(PhoneMessage.Key(19, KeyAction.Down))))
        assertEquals("520508a4011003", hex(AndroidTvMessage.of(PhoneMessage.Key(164, KeyAction.Press))))
    }

    @Test
    fun `reads back what it wrote`() {
        val message = ProtoMessage.parse(
            proto {
                int(1, 300)
                int(2, -1)
                string(3, "Wohnzimmer ü")
                message(16) { int(1, 1) }
                message(16) { int(1, 2) }
            },
        )
        assertEquals(300, message.int(1))
        assertEquals(-1, message.int(2))
        assertEquals("Wohnzimmer ü", message.string(3))
        assertEquals(listOf(1, 2), message.messages(16).map { it.int(1) })
    }

    @Test
    fun `a field that is missing or of another type reads as its default`() {
        val message = ProtoMessage.parse(proto { string(1, "text") })
        assertEquals(7, message.int(1, 7))
        assertEquals("", message.string(2))
        assertEquals(null, ProtoMessage.parse(ByteArray(0)).firstField)
    }

    @Test
    fun `skips the numbers it has no use for`() {
        // 1: fixed64, 2: fixed32, 3: 5
        val message = ProtoMessage.parse(byteArrayOf(0x09, 1, 2, 3, 4, 5, 6, 7, 8, 0x15, 1, 2, 3, 4, 0x18, 5))
        assertEquals(5, message.int(3))
    }

    @Test
    fun `a cut off message is an error`() {
        val whole = proto { string(1, "text") }
        assertThrows(IOException::class.java) { ProtoMessage.parse(whole.copyOf(whole.size - 1)) }
        assertThrows(IOException::class.java) { ProtoMessage.parse(byteArrayOf(0x08, 0x80.toByte())) }
    }

    @Test
    fun `frames of every length survive the stream`() {
        for (size in listOf(0, 1, 127, 128, 20_000)) {
            val out = ByteArrayOutputStream()
            val message = ByteArray(size) { it.toByte() }
            out.writeFrame(message)
            out.writeFrame(byteArrayOf(9))
            val input = ByteArrayInputStream(out.toByteArray())
            assertArrayEquals(message, input.readFrame())
            assertArrayEquals(byteArrayOf(9), input.readFrame())
            assertThrows(EOFException::class.java) { input.readFrame() }
        }
    }

    @Test
    fun `a frame without end is refused before its memory is taken`() {
        val out = ByteArrayInputStream(byteArrayOf(-1, -1, -1, -1, 0x7F))
        assertThrows(IOException::class.java) { out.readFrame() }
    }
}
