package org.cygnusx1.eeremote.protocol

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MdnsTest {
    private val shield = FoundTv("SHIELD Wohnzimmer.TV", "192.168.1.20", 6466)

    /** An answer as Android's own responder packs it: names that end like an earlier one jump there. */
    private fun answer(lifetime: Int = 120, host: Boolean = true): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).run {
            intArrayOf(0, 0x8400, 0, 1, 0, if (host) 3 else 1).forEach(::writeShort)
            // PTR, its service name at 12, "local" at 35
            for (label in listOf("_androidtvremote2", "_tcp", "local")) label(label)
            writeByte(0)
            record(12, lifetime, 23) { label("SHIELD Wohnzimmer.TV"); writeShort(0xC00C) }
            val instance = 12 + 30 + 10
            // SRV
            writeShort(0xC000 or instance)
            record(33, lifetime, 16) { writeShort(0); writeShort(0); writeShort(6466); label("Android"); writeShort(0xC000 or 35) }
            if (!host) return@run
            val hostName = instance + 23 + 2 + 10 + 6
            // TXT
            writeShort(0xC000 or instance)
            record(16, lifetime, 21) { label("bt=00:11:22:33:44:55") }
            // A, named in other letters than the SRV has it
            label("ANDROID"); writeShort(0xC000 or 35)
            record(1, lifetime, 4) { write(byteArrayOf(192.toByte(), 168.toByte(), 1, 20)) }
            check(hostName > 0)
        }
        return bytes.toByteArray()
    }

    private fun DataOutputStream.label(text: String) {
        writeByte(text.length)
        writeBytes(text)
    }

    private fun DataOutputStream.record(type: Int, lifetime: Int, length: Int, content: DataOutputStream.() -> Unit) {
        writeShort(type)
        writeShort(0x8001)
        writeInt(lifetime)
        writeShort(length)
        val before = size()
        content()
        assertEquals(length, size() - before)
    }

    @Test
    fun `asks for the remote service`() {
        val query = Mdns.query(Mdns.SERVICE)
        assertEquals(12 + 30 + 4, query.size)
        assertTrue(Mdns.parse(query).tvs.isEmpty())
    }

    @Test
    fun `finds the TV in an answer`() {
        assertEquals(listOf(shield), Mdns.parse(answer()).tvs)
    }

    @Test
    fun `an answer without the address gives no TV`() {
        assertTrue(Mdns.parse(answer(host = false)).tvs.isEmpty())
    }

    @Test
    fun `other packets give none, however broken`() {
        val whole = answer()
        for (length in whole.indices) Mdns.parse(whole.copyOf(length))
        // A name that jumps to itself
        assertTrue(Mdns.parse(byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 0, 0xC0.toByte(), 12)).tvs.isEmpty())
    }

    @Test
    fun `forgets a TV that says goodbye, or nothing anymore`() {
        var time = 0L
        val seen = SeenTvs { time }
        seen.add(Mdns.parse(answer()))
        assertEquals(listOf(shield), seen.current())
        seen.add(Mdns.parse(answer(lifetime = 0)))
        assertEquals(emptyList<FoundTv>(), seen.current())

        seen.add(Mdns.parse(answer()))
        time += 10_000
        assertEquals(listOf(shield), seen.current())
        time += 5_000
        assertEquals(emptyList<FoundTv>(), seen.current())
    }
}
