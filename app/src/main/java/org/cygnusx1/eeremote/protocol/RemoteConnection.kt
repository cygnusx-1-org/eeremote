package org.cygnusx1.eeremote.protocol

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** The TV doesn't know this phone anymore. */
class NotPairedException(cause: Throwable) : IOException("Not paired", cause)

/** What answers at the address doesn't have the paired TV's certificate. */
class AnotherTvException(cause: Throwable) : IOException("Another TV", cause)

/**
 * The TV took the connection and ended it before saying anything. One that doesn't know this phone does so when its reason
 * gets lost on the way, and one that's just starting too.
 */
class TurnedDownException(cause: Throwable) : IOException("The TV ended the connection", cause)

/** One connection to a paired TV. */
class RemoteConnection(
    private val sockets: SocketMaker, private val identity: ClientIdentity, private val device: DeviceInfo,
    private val host: String, private val port: Int, private val tvCertificate: X509Certificate,
) {
    // One writer sends them in order. Without a limit: a dropped "key up" would leave the key held on the TV, and a
    // connection that stands still ends after READ_TIMEOUT anyway.
    private val outgoing = Channel<ByteArray>(Channel.UNLIMITED)

    /** Queues [message] for the TV. After the connection has ended it goes nowhere. */
    fun send(message: ByteArray) {
        outgoing.trySend(message)
    }

    /**
     * Connects, and calls [onMessage] in the caller's context for each message of the TV's, after it was answered where the
     * protocol wants an answer. The keys work from [TvMessage.SetActive] on.
     *
     * It never returns: it ends with an [IOException] when the connection does, or by cancelling.
     */
    suspend fun hold(onMessage: (TvMessage) -> Unit) {
        val incoming = Channel<TvMessage>(Channel.BUFFERED)
        coroutineScope {
            launch(Dispatchers.IO) {
                try {
                    exchange(incoming)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    incoming.close(e)
                }
            }
            for (message in incoming) onMessage(message)
        }
    }

    private suspend fun exchange(incoming: Channel<TvMessage>) {
        var configured = false
        try {
            withTlsConnection(sockets, host, port, identity, tvCertificate, READ_TIMEOUT) { connection ->
                launch {
                    val output = connection.socket.outputStream
                    for (message in outgoing) output.writeFrame(message)
                }
                val input = connection.socket.inputStream
                var features = 0
                while (true) {
                    val message = TvMessage.parse(input.readFrame())
                    configured = true
                    when (message) {
                        is TvMessage.Configure -> {
                            features = message.features and Feature.USED
                            send(PhoneMessage.configure(features, device))
                        }
                        TvMessage.SetActive -> send(PhoneMessage.setActive(features))
                        is TvMessage.Ping -> send(PhoneMessage.pong(message.number))
                        else -> Unit
                    }
                    incoming.send(message)
                }
            }
        } catch (e: IOException) {
            // With TLS 1.3 the TV turns down our certificate after our side of the handshake is done, so on the first read
            throw when {
                configured || e is SocketTimeoutException || e is ConnectException || e is NoRouteToHostException -> e
                e.causes().any { it is CertificateException } -> AnotherTvException(e)
                e is SSLException && e.turnsDownCertificate() -> NotPairedException(e)
                else -> TurnedDownException(e)
            }
        }
    }

    /**
     * Whether the TV turned down our certificate, with an alert that says so. Any other TLS failure, like a connection cut
     * off by a TV that's just starting, says nothing about the pairing.
     */
    private fun SSLException.turnsDownCertificate() = causes().any {
        val text = it.message.orEmpty()
        text.contains("certificate", ignoreCase = true) || text.contains("unknown_ca", ignoreCase = true)
    }

    private fun Throwable.causes() = generateSequence(this) { it.cause }

    private companion object {
        /** The TV pings every 5 seconds, so three missed ones mean it's gone. */
        const val READ_TIMEOUT = 16_000
    }
}
