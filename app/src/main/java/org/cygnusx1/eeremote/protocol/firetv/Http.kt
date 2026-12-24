package org.cygnusx1.eeremote.protocol.firetv

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal class HttpAnswer(val status: Int, val body: String) {
    val isOk get() = status in 200..299
}

/** The little of HTTP 1.1 that a Fire TV needs. */
internal object Http {
    private const val LONGEST_LINE = 8_192
    private const val LONGEST_BODY = 1 shl 20
    private const val MOST_HEADERS = 100

    /** @param body null for a request that has none, unlike one with an empty body */
    fun write(output: OutputStream, method: String, path: String, headers: Map<String, String>, body: ByteArray?) {
        val head = buildString {
            append("$method $path HTTP/1.1\r\n")
            for ((name, value) in headers) append("$name: $value\r\n")
            if (body != null) append("Content-Length: ${body.size}\r\n")
            append("\r\n")
        }
        // At once, so it's one packet
        output.write(head.toByteArray() + (body ?: ByteArray(0)))
        output.flush()
    }

    /** @return the status and the headers, by their names in lower case */
    fun readHead(input: InputStream): Pair<Int, Map<String, String>> {
        val status = readLine(input).split(" ").getOrNull(1)?.toIntOrNull() ?: throw IOException("Not an HTTP answer")
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) return status to headers
            if (headers.size == MOST_HEADERS) throw IOException("Too many headers")
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
        }
    }

    fun readAnswer(input: InputStream): HttpAnswer {
        val (status, headers) = readHead(input)
        val length = headers["content-length"]?.toIntOrNull() ?: throw IOException("An answer without its length")
        if (length !in 0..LONGEST_BODY) throw IOException("An answer of $length bytes")
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val count = input.read(body, read, length - read)
            if (count < 0) throw EOFException("The TV left in the middle of an answer")
            read += count
        }
        return HttpAnswer(status, String(body))
    }

    private fun readLine(input: InputStream): String {
        val line = StringBuilder()
        while (true) {
            when (val next = input.read()) {
                -1 -> throw EOFException("The TV ended the connection")
                '\n'.code -> return line.toString().removeSuffix("\r")
                else -> line.append(next.toChar())
            }
            if (line.length > LONGEST_LINE) throw IOException("A line without end")
        }
    }
}

/** What a Fire TV says and is told is one flat object each time. */
internal object Json {
    private const val TEXT = """([^"\\]*+(?:\\.[^"\\]*+)*+)"""
    private val FIELD = Regex(""""$TEXT"\s*:\s*(?:"$TEXT"|([^\s,{}\[\]"]+))""")
    private val ESCAPED = Regex("""\\(u[0-9a-fA-F]{4}|.)""")

    /** The object's fields, numbers and booleans as they're written. One that is null is left out. */
    fun read(text: String): Map<String, String> = buildMap {
        for (field in FIELD.findAll(text)) {
            val (name, string, other) = field.destructured
            if (field.groups[2] != null) put(unescape(name), unescape(string)) else if (other != "null") put(unescape(name), other)
        }
    }

    fun write(name: String, value: String) = buildString {
        append("{\"").append(name).append("\":\"")
        for (char in value) {
            when {
                char == '"' || char == '\\' -> append('\\').append(char)
                char < ' ' -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
        append("\"}")
    }

    private fun unescape(text: String) = ESCAPED.replace(text) {
        val escape = it.groupValues[1]
        when (escape[0]) {
            'u' -> escape.drop(1).toInt(16).toChar().toString()
            'n' -> "\n"
            't' -> "\t"
            'r' -> "\r"
            'b' -> "\b"
            'f' -> "\u000C"
            else -> escape
        }
    }
}
