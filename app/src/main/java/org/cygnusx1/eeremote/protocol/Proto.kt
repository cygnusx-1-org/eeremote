package org.cygnusx1.eeremote.protocol

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** The few parts of protobuf's wire format the remote's messages use. */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun int(field: Int, value: Int) = apply {
        varint(field.toLong() shl 3)
        varint(value.toLong())
    }

    fun bytes(field: Int, value: ByteArray) = apply {
        varint((field.toLong() shl 3) or LENGTH_DELIMITED.toLong())
        varint(value.size.toLong())
        out.write(value, 0, value.size)
    }

    fun string(field: Int, value: String) = bytes(field, value.toByteArray())

    fun message(field: Int, content: ProtoWriter.() -> Unit = {}) = bytes(field, proto(content))

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun varint(value: Long) {
        var rest = value
        while (rest and 0x7F.inv() != 0L) {
            out.write((rest.toInt() and 0x7F) or 0x80)
            rest = rest ushr 7
        }
        out.write(rest.toInt())
    }
}

fun proto(content: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(content).toByteArray()

/** A parsed message. A field that is missing, or of another type than asked for, reads as its default. */
class ProtoMessage private constructor(private val fields: List<Pair<Int, Any>>) {
    /** The first field's number: which message a wrapper with one field out of many carries. */
    val firstField: Int? get() = fields.firstOrNull()?.first

    fun has(field: Int) = fields.any { it.first == field }

    fun int(field: Int, default: Int = 0): Int = (last(field) as? Long)?.toInt() ?: default

    fun bool(field: Int): Boolean = int(field) != 0

    fun bytes(field: Int): ByteArray = last(field) as? ByteArray ?: ByteArray(0)

    fun string(field: Int): String = String(bytes(field))

    fun message(field: Int): ProtoMessage = parse(bytes(field))

    fun messages(field: Int): List<ProtoMessage> = fields.filter { it.first == field }.mapNotNull { (it.second as? ByteArray)?.let(::parse) }

    private fun last(field: Int): Any? = fields.lastOrNull { it.first == field }?.second

    companion object {
        fun parse(data: ByteArray): ProtoMessage {
            val reader = Reader(data)
            val fields = mutableListOf<Pair<Int, Any>>()
            while (!reader.atEnd) {
                val tag = reader.varint()
                val value: Any = when (val type = (tag and 7).toInt()) {
                    VARINT -> reader.varint()
                    FIXED64 -> reader.take(8)
                    LENGTH_DELIMITED -> reader.take(reader.varint())
                    FIXED32 -> reader.take(4)
                    else -> throw IOException("Unknown wire type $type")
                }
                fields += (tag ushr 3).toInt() to value
            }
            return ProtoMessage(fields)
        }
    }

    private class Reader(private val data: ByteArray) {
        private var position = 0
        val atEnd get() = position >= data.size

        fun varint(): Long = readVarint { if (atEnd) throw EOFException("Cut off number") else data[position++].toInt() and 0xFF }

        fun take(count: Long): ByteArray {
            if (count < 0 || count > data.size - position) throw EOFException("Cut off field")
            return data.copyOfRange(position, position + count.toInt()).also { position += count.toInt() }
        }

        fun take(count: Int) = take(count.toLong())
    }
}

private const val VARINT = 0
private const val FIXED64 = 1
private const val LENGTH_DELIMITED = 2
private const val FIXED32 = 5

/** More than any message of the remote's, so a broken stream can't ask for memory without end. */
private const val MAX_FRAME = 1 shl 20

/** Both connections send each message with its length before it. */
fun OutputStream.writeFrame(message: ByteArray) {
    val frame = ByteArrayOutputStream(message.size + 5)
    var length = message.size
    while (length > 0x7F) {
        frame.write((length and 0x7F) or 0x80)
        length = length ushr 7
    }
    frame.write(length)
    frame.write(message, 0, message.size)
    write(frame.toByteArray())
    flush()
}

/** @throws EOFException when the other side closed the connection */
fun InputStream.readFrame(): ByteArray {
    val length = readVarint { read().also { if (it < 0) throw EOFException("Connection closed") } }
    if (length < 0 || length > MAX_FRAME) throw IOException("Message of $length bytes")
    val message = ByteArray(length.toInt())
    var filled = 0
    while (filled < message.size) {
        val count = read(message, filled, message.size - filled)
        if (count < 0) throw EOFException("Connection closed")
        filled += count
    }
    return message
}

private inline fun readVarint(next: () -> Int): Long {
    var value = 0L
    var shift = 0
    while (shift < 64) {
        val byte = next()
        value = value or ((byte and 0x7F).toLong() shl shift)
        if (byte < 0x80) return value
        shift += 7
    }
    throw IOException("Number too long")
}
