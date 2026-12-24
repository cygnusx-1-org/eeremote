package org.cygnusx1.eeremote.protocol

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.cygnusx1.eeremote.protocol.firetv.FireTvPorts

/** A TV in the network, by the name its owner gave it. Two of another [kind] may have the same one. */
data class FoundTv(val name: String, val host: String, val port: Int, val kind: TvKind = TvKind.AndroidTv) {
    fun isSameAs(other: FoundTv?) = name == other?.name && kind == other.kind
}

/**
 * Finds the TVs that announce their remote service over mDNS. What a Fire TV announces isn't that but another service, which
 * Amazon's speakers and tablets have too.
 *
 * @param isFireTv asks one that announces it whether it's a Fire TV
 */
class MdnsBrowser(
    private val networkInterface: NetworkInterface,
    private val isFireTv: suspend (host: String) -> Boolean,
    private val bind: (MulticastSocket) -> Unit = {},
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** The TVs that answer, sorted by name, each time they change. Searches for as long as it's collected. */
    fun browse(): Flow<List<FoundTv>> = channelFlow {
        val socket = MulticastSocket(null)
        // Started at once: cancelled before that, it would never close the socket
        launch(start = CoroutineStart.UNDISPATCHED) {
            // Not a try/finally around the receiving loop: only closing the socket ends its wait
            try {
                awaitCancellation()
            } finally {
                socket.close()
            }
        }
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(PORT))
            bind(socket)
            socket.networkInterface = networkInterface
            socket.joinGroup(InetSocketAddress(GROUP, PORT), networkInterface)
        } catch (e: IOException) {
            socket.close()
            return@channelFlow // This network can't be searched, e.g. it's just gone
        }

        val tvs = SeenTvs(now)
        launch {
            val queries = Mdns.SERVICES.keys.map(Mdns::query)
            var pause = FIRST_PAUSE
            while (isActive) {
                try {
                    for (query in queries) socket.send(DatagramPacket(query, query.size, GROUP, PORT))
                } catch (e: IOException) {
                    // The network is changing: the next try finds it back, or the search is started anew for another one
                }
                delay(pause)
                pause = (pause * 2).coerceAtMost(LONGEST_PAUSE)
                send(tvs.current())
            }
        }
        val asked = ConcurrentHashMap.newKeySet<String>()
        val packet = DatagramPacket(ByteArray(9000), 9000)
        while (isActive) {
            try {
                socket.receive(packet)
            } catch (e: IOException) {
                break
            }
            val answer = Mdns.parse(packet.data.copyOf(packet.length))
            tvs.add(answer)
            send(tvs.current())
            for (tv in answer.tvs) {
                if (tv.kind != TvKind.FireTv || !asked.add(tv.host)) continue
                launch {
                    if (isFireTv(tv.host)) {
                        tvs.confirm(tv.host)
                        send(tvs.current())
                    } else {
                        // It may only just be starting: its next answer gives it another chance
                        asked -= tv.host
                    }
                }
            }
        }
    }.flowOn(Dispatchers.IO).distinctUntilChanged()

    private companion object {
        val GROUP: InetAddress = InetAddress.getByName("224.0.0.251")
        const val PORT = 5353
        const val FIRST_PAUSE = 500L
        const val LONGEST_PAUSE = 3_000L
    }
}

/** Drops a TV that says goodbye, and one that hasn't answered the last few queries. A Fire TV has to be confirmed as one. */
internal class SeenTvs(private val now: () -> Long) {
    private val seen = LinkedHashMap<String, Pair<FoundTv, Long>>()
    private val confirmed = HashSet<String>()

    @Synchronized
    fun add(answer: Mdns.Answer) {
        answer.gone.forEach(seen::remove)
        answer.found.forEach { (id, tv) -> seen[id] = tv to now() }
    }

    @Synchronized
    fun confirm(host: String) {
        confirmed += host
    }

    @Synchronized
    fun current(): List<FoundTv> {
        seen.values.removeAll { (_, time) -> now() - time > FORGET_AFTER }
        return seen.values.map { it.first }.filter { it.kind != TvKind.FireTv || it.host in confirmed }
            .distinctBy { it.name to it.kind }.sortedBy { it.name.lowercase() }
    }

    private companion object {
        const val FORGET_AFTER = 12_000L
    }
}

/** The part of DNS that a search for some services needs. */
internal object Mdns {
    val SERVICES = mapOf(
        listOf("_androidtvremote2", "_tcp", "local") to TvKind.AndroidTv,
        listOf("_amzn-wplay", "_tcp", "local") to TvKind.FireTv,
    )

    private const val TYPE_A = 1
    private const val TYPE_PTR = 12
    private const val TYPE_TXT = 16
    private const val TYPE_SRV = 33
    private const val CLASS_IN = 1
    private const val MAX_JUMPS = 32

    /** @param found by what their service is called in the network, as are those that are [gone] */
    class Answer(val found: Map<String, FoundTv>, val gone: List<String>) {
        val tvs get() = found.values.toList()
    }

    fun query(service: List<String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).run {
            intArrayOf(0, 0, 1, 0, 0, 0).forEach(::writeShort)
            service.forEach { label ->
                val text = label.toByteArray()
                writeByte(text.size)
                write(text)
            }
            writeByte(0)
            writeShort(TYPE_PTR)
            writeShort(CLASS_IN)
        }
        return bytes.toByteArray()
    }

    /** The TVs in a packet. Anything else on the network's mDNS, broken packets included, gives none. */
    fun parse(packet: ByteArray): Answer = try {
        read(Reader(packet))
    } catch (e: IndexOutOfBoundsException) {
        Answer(emptyMap(), emptyList())
    }

    private class Service(val kind: TvKind, val instance: String, val host: String, val port: Int)

    private fun read(reader: Reader): Answer {
        reader.skip(2)
        val isResponse = reader.short() and 0x8000 != 0
        val questions = reader.short()
        val records = reader.short() + reader.short() + reader.short()
        if (!isResponse) return Answer(emptyMap(), emptyList())
        repeat(questions) {
            reader.name()
            reader.skip(4)
        }

        val services = LinkedHashMap<String, Service>()
        val addresses = HashMap<String, String>()
        val texts = HashMap<String, List<String>>()
        val gone = mutableListOf<String>()
        repeat(records) {
            val name = reader.name()
            val type = reader.short()
            reader.skip(2)
            val lifetime = (reader.short() shl 16) or reader.short()
            val length = reader.short()
            val end = reader.position + length
            when (type) {
                TYPE_PTR -> if (lifetime == 0 && name.kind() != null) gone += reader.name().key()
                TYPE_SRV -> name.drop(1).kind()?.let { kind ->
                    reader.skip(4)
                    val port = reader.short()
                    val host = reader.name().key()
                    // The next port has to be one too: pairing is there
                    if (lifetime == 0) gone += name.key() else if (port in 1..65534) services[name.key()] = Service(kind, name[0], host, port)
                }
                TYPE_TXT -> texts[name.key()] = buildList { while (reader.position < end) add(String(reader.bytes(reader.byte()))) }
                TYPE_A -> if (length == 4) addresses[name.key()] = (InetAddress.getByAddress(reader.bytes(4)) as Inet4Address).hostAddress.orEmpty()
            }
            reader.position = end
        }
        val found = LinkedHashMap<String, FoundTv>()
        for ((id, service) in services) {
            val address = addresses[service.host] ?: continue
            found[id] = when (service.kind) {
                TvKind.AndroidTv -> FoundTv(service.instance, address, service.port)
                // The announced port is another service's
                TvKind.FireTv -> FoundTv(texts[id]?.nameOfFireTv() ?: continue, address, FireTvPorts.REMOTE, TvKind.FireTv)
            }
        }
        return Answer(found, gone)
    }

    private fun List<String>.nameOfFireTv() = firstOrNull { it.startsWith("n=") }?.drop(2)?.ifBlank { null }

    private fun List<String>.kind(): TvKind? = SERVICES.entries.find { (service, _) -> service.joinToString(".") == key() }?.value

    private fun List<String>.key() = joinToString(".").lowercase()

    private class Reader(private val data: ByteArray) {
        var position = 0

        fun skip(count: Int) {
            position += count
        }

        fun byte(): Int = data[position++].toInt() and 0xFF

        fun short(): Int = (byte() shl 8) or byte()

        fun bytes(count: Int): ByteArray = ByteArray(count) { byte().toByte() }

        /** A name's labels. A repeated ending is written as a jump to where it was first. */
        fun name(): List<String> {
            val labels = mutableListOf<String>()
            var after = -1
            var jumps = 0
            while (true) {
                val length = byte()
                when {
                    length == 0 -> break
                    length and 0xC0 == 0xC0 -> {
                        val target = ((length and 0x3F) shl 8) or byte()
                        if (after < 0) after = position
                        if (++jumps > MAX_JUMPS) throw IndexOutOfBoundsException("Name without end")
                        position = target
                    }
                    else -> labels += String(bytes(length))
                }
            }
            if (after >= 0) position = after
            return labels
        }
    }
}
