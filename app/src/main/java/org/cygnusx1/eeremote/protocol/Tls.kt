package org.cygnusx1.eeremote.protocol

import android.annotation.SuppressLint
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Makes the sockets, so they go out over Wi-Fi even while the phone prefers its mobile network or a VPN. */
fun interface SocketMaker {
    fun create(): Socket
}

internal class TlsConnection(val socket: SSLSocket, val tvCertificate: X509Certificate)

/**
 * Runs [block] on an I/O thread with a connection to a TV. Cancelling closes the socket, which ends the reads and writes that
 * wait on it.
 *
 * @param identity the certificate the phone shows, or null when the TV doesn't ask for one
 * @param expected the certificate the TV has to show, or null while pairing
 * @param maker who has to have signed the TV's certificate, or null when it's signed by itself
 */
internal suspend fun <T> withTlsConnection(
    sockets: SocketMaker, host: String, port: Int, identity: ClientIdentity?, expected: X509Certificate?, readTimeout: Int,
    maker: X509Certificate? = null, block: suspend CoroutineScope.(TlsConnection) -> T,
): T = withContext(Dispatchers.IO) {
    val plain = sockets.create()
    var secure: SSLSocket? = null
    try {
        coroutineScope {
            val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    runCatching { secure?.close() }
                    runCatching { plain.close() }
                }
            }
            try {
                plain.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT)
                plain.tcpNoDelay = true
                val trust = TvTrust(expected, maker)
                val keys = identity?.let { arrayOf(IdentityKeys(it)) }
                val context = SSLContext.getInstance("TLS").apply { init(keys, arrayOf(trust), null) }
                val socket = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
                secure = socket
                socket.soTimeout = readTimeout
                socket.startHandshake()
                block(TlsConnection(socket, trust.seen ?: throw IOException("The TV showed no certificate")))
            } finally {
                closer.cancel()
            }
        }
    } catch (e: Exception) {
        // Closing the socket makes what waits on it fail, in one way or another, which would hide the cancelling from the caller
        ensureActive()
        throw e
    }
}

private const val CONNECT_TIMEOUT = 4_000

/** Shows the phone's certificate whatever authorities the TV asks for: it's signed by none. */
private class IdentityKeys(private val identity: ClientIdentity) : X509ExtendedKeyManager() {
    override fun chooseClientAlias(keyTypes: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
    override fun chooseEngineClientAlias(keyTypes: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
    override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(identity.certificate)
    override fun getPrivateKey(alias: String?): PrivateKey = identity.key
    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null

    private companion object {
        const val ALIAS = "remote"
    }
}

/**
 * No authority the phone knows has signed a TV's certificate, and no name in it is the TV's address. What counts is that it's
 * the one the TV had when it was paired, and before that the code or the [maker].
 */
@SuppressLint("CustomX509TrustManager")
private class TvTrust(private val expected: X509Certificate?, private val maker: X509Certificate?) : X509TrustManager {
    @Volatile
    var seen: X509Certificate? = null
        private set

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val certificate = chain?.firstOrNull() ?: throw CertificateException("The TV showed no certificate")
        if (expected != null && certificate != expected) throw CertificateException("Not the certificate of the paired TV")
        if (maker != null && !chain.leadsTo(maker)) throw CertificateException("Not a certificate of the TV's maker")
        seen = certificate
    }

    private fun Array<out X509Certificate>.leadsTo(maker: X509Certificate): Boolean = try {
        for (index in 1..lastIndex) {
            // Otherwise any TV could sign for others
            if (this[index].basicConstraints < 0) return false
            this[index - 1].verify(this[index].publicKey)
        }
        if (last() != maker) last().verify(maker.publicKey)
        true
    } catch (e: GeneralSecurityException) {
        false
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("Not a server")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
