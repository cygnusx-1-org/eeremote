package org.cygnusx1.eeremote.protocol

import java.io.IOException
import java.net.ConnectException
import java.security.cert.X509Certificate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** The TV doesn't know this phone anymore. */
class NotPairedException(cause: Throwable? = null) : IOException("Not paired", cause)

/** What answers at the address doesn't have the paired TV's certificate. */
class AnotherTvException(cause: Throwable) : IOException("Another TV", cause)

/** The TV is somewhere else now, at [tv]. */
class MovedException(val tv: FoundTv) : IOException("Moved to ${tv.host}")

/**
 * What a TV is, by the remote service it has.
 *
 * @param codeLength how many characters the code has that it shows for the pairing
 * @param hexadecimal whether those are more than digits
 */
enum class TvKind(val codeLength: Int, val hexadecimal: Boolean) {
    /** Android TV and Google TV, with Google's remote service: see docs/PROTOCOL.md. */
    AndroidTv(Pairing.CODE_LENGTH, hexadecimal = true),

    /** Fire TV, with Amazon's: see docs/PROTOCOL-FIRETV.md. */
    FireTv(4, hexadecimal = false),
}

/**
 * What the phone keeps of a pairing.
 *
 * @param certificate the TV's, to be expected on every connection
 * @param token what a Fire TV knows the phone by. An Android TV knows it by the phone's own certificate.
 */
data class Paired(val certificate: X509Certificate, val token: String? = null)

/** How the TVs of one [TvKind] are paired and connected. */
interface TvProtocol {
    /** @param askCode called once the TV shows the code */
    suspend fun pair(tv: FoundTv, askCode: suspend () -> String): Paired

    fun connection(tv: FoundTv, paired: Paired): TvConnection
}

/** One connection to a paired TV. */
interface TvConnection {
    /** Queues [message] for the TV. After the connection has ended it goes nowhere. */
    fun send(message: PhoneMessage)

    /**
     * Connects, and calls [onMessage] in the caller's context for each message of the TV's. The keys work from
     * [TvMessage.SetActive] on.
     *
     * It never returns: it ends with an [IOException] when the connection does, or by cancelling.
     */
    suspend fun hold(onMessage: (TvMessage) -> Unit)
}

class AndroidTvProtocol(private val sockets: SocketMaker, private val identity: ClientIdentity, private val device: DeviceInfo) : TvProtocol {
    override suspend fun pair(tv: FoundTv, askCode: suspend () -> String) =
        Paired(Pairing(sockets, identity, device).pair(tv.host, tv.port, askCode))

    override fun connection(tv: FoundTv, paired: Paired) = RemoteConnection(sockets, identity, device, tv.host, tv.port, paired.certificate)
}

/**
 * Runs [exchange] on an I/O thread, and calls [onMessage] in the caller's context for each message it sends on. It never
 * returns: it ends with the exchange's exception, or by cancelling.
 */
internal suspend fun relay(onMessage: (TvMessage) -> Unit, exchange: suspend (SendChannel<TvMessage>) -> Unit) {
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

internal fun Throwable.causes() = generateSequence(this) { it.cause }

/** Whether there's nobody listening at the port of a TV that is there. */
internal fun Throwable.isRefused() = causes().any { it is ConnectException && it.message.orEmpty().contains("refused", ignoreCase = true) }
