package org.cygnusx1.eeremote.protocol.firetv

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HttpTest {
    private fun written(body: ByteArray?) = ByteArrayOutputStream().also { Http.write(it, "POST", "/a?b=c", mapOf("Host" to "tv:1"), body) }.toString()

    @Test
    fun `writes a request, and tells that an empty body is one`() {
        assertEquals("POST /a?b=c HTTP/1.1\r\nHost: tv:1\r\n\r\n", written(null))
        assertEquals("POST /a?b=c HTTP/1.1\r\nHost: tv:1\r\nContent-Length: 0\r\n\r\n", written(ByteArray(0)))
        assertEquals("POST /a?b=c HTTP/1.1\r\nHost: tv:1\r\nContent-Length: 3\r\n\r\nü!", written("ü!".toByteArray()))
    }

    @Test
    fun `reads one answer after the other`() {
        val stream = ("HTTP/1.1 200 OK\r\ncontent-length: 3\r\ndate: Thu, 24 Dec 2026 05:05:25 GMT\r\n\r\nü!" +
            "HTTP/1.1 403 Forbidden\r\nContent-Length:0\r\n\r\n").byteInputStream()
        assertEquals("ü!", Http.readAnswer(stream).body)
        assertEquals(403, Http.readAnswer(stream).status)
        assertThrows(EOFException::class.java) { Http.readAnswer(stream) }
    }

    @Test
    fun `an answer that is cut off, endless or none is an error`() {
        val ok = "HTTP/1.1 200 OK\r\n"
        for (answer in listOf("${ok}content-length: 9\r\n\r\nshort", "$ok\r\nno length", "nothing\r\n\r\n", "a".repeat(10_000))) {
            assertThrows(IOException::class.java) { Http.readAnswer(answer.byteInputStream()) }
        }
        assertThrows(IOException::class.java) { Http.readAnswer("HTTP/1.1 200 OK\r\ncontent-length: 2000000000\r\n\r\n".byteInputStream()) }
    }

    @Test
    fun `reads an object's fields`() {
        val fields = Json.read("""{"mode":null, "state" : "visible","text":"say \"hi\" \\ ü\/", "count":3,"on":true,"empty":""}""")
        assertEquals(mapOf("state" to "visible", "text" to "say \"hi\" \\ ü/", "count" to "3", "on" to "true", "empty" to ""), fields)
        assertEquals(emptyMap<String, String>(), Json.read("<html>"))
        // Not by going deeper for each character
        assertEquals(100_000, Json.read(Json.write("text", "\\".repeat(100_000))).getValue("text").length)
    }

    @Test
    fun `writes any text as one field`() {
        assertEquals("""{"text":"a\"b\\c\u000a😀"}""", Json.write("text", "a\"b\\c\n😀"))
    }
}
