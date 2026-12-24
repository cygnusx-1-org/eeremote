package org.cygnusx1.eeremote.protocol

import java.io.IOException
import java.math.BigInteger
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** The code isn't the one on the TV, which shows a new one for the next try. */
class WrongCodeException : IOException("Wrong code")

/** The TV ended the pairing while it was showing the code, e.g. because someone pressed Back there. */
class PairingEndedException(cause: Throwable) : IOException("The TV ended the pairing", cause)

/** Pairs the phone with a TV, once per TV: the TV shows six characters, which the user types on the phone. */
class Pairing(private val sockets: SocketMaker, private val identity: ClientIdentity, private val device: DeviceInfo) {
    /**
     * @param port the TV's remote port. Pairing is on the next one.
     * @param askCode called once the TV shows the code
     * @return the TV's certificate, to be expected on every connection from now on
     */
    suspend fun pair(host: String, port: Int, askCode: suspend () -> String): X509Certificate =
        withTlsConnection(sockets, host, port + 1, identity, expected = null, readTimeout = ANSWER_TIMEOUT) { connection ->
            val input = connection.socket.inputStream
            val output = connection.socket.outputStream
            fun send(status: Int = STATUS_OK, content: ProtoWriter.() -> Unit = {}) = output.writeFrame(
                proto {
                    int(1, PROTOCOL_VERSION)
                    int(2, status)
                    content()
                },
            )

            fun receive(field: Int): ProtoMessage {
                val message = ProtoMessage.parse(input.readFrame())
                val status = message.int(2)
                if (status == STATUS_BAD_SECRET) throw WrongCodeException()
                if (status != STATUS_OK) throw IOException("The TV refused the pairing: $status")
                if (!message.has(field)) throw IOException("Unexpected answer ${message.firstField} to the pairing")
                return message.message(field)
            }

            send {
                message(PAIRING_REQUEST) {
                    string(1, device.packageName)
                    string(2, "${device.maker} ${device.model}")
                }
            }
            receive(PAIRING_REQUEST_ACK)
            send {
                message(OPTIONS) {
                    message(1) { codeFormat() }
                    int(3, ROLE_INPUT)
                }
            }
            receive(OPTIONS)
            send {
                message(CONFIGURATION) {
                    message(1) { codeFormat() }
                    int(2, ROLE_INPUT)
                }
            }
            receive(CONFIGURATION_ACK)

            // The TV shows the code now. It says nothing more until it has our answer, unless it gives up.
            connection.socket.soTimeout = 0
            val answer = async { runCatching { receive(SECRET_ACK) } }
            val asked = async { askCode() }
            val code = select {
                asked.onAwait { it }
                answer.onAwait { throw PairingEndedException(it.exceptionOrNull() ?: IOException("Answer before the code")) }
            }

            val secret = secretFor(code, identity.certificate, connection.tvCertificate)
            if (secret == null) {
                send(STATUS_BAD_SECRET)
                throw WrongCodeException()
            }
            send { message(SECRET) { bytes(1, secret) } }
            // Not the socket's timeout: it doesn't change for a read that's already waiting
            val accepted = withTimeoutOrNull(ANSWER_TIMEOUT.toLong()) { answer.await() } ?: throw SocketTimeoutException()
            accepted.getOrThrow()
            connection.tvCertificate
        }

    private fun ProtoWriter.codeFormat() {
        int(1, ENCODING_HEXADECIMAL)
        int(2, CODE_LENGTH)
    }

    companion object {
        const val CODE_LENGTH = 6
        private const val PROTOCOL_VERSION = 2
        private const val STATUS_OK = 200
        private const val STATUS_BAD_SECRET = 402
        private const val PAIRING_REQUEST = 10
        private const val PAIRING_REQUEST_ACK = 11
        private const val OPTIONS = 20
        private const val CONFIGURATION = 30
        private const val CONFIGURATION_ACK = 31
        private const val SECRET = 40
        private const val SECRET_ACK = 41
        private const val ENCODING_HEXADECIMAL = 3
        private const val ROLE_INPUT = 1
        private const val ANSWER_TIMEOUT = 10_000

        /**
         * What proves the code to the TV: a hash of both certificates' keys and the code's last two bytes. The code's first
         * byte is the hash's, so a mistyped code shows here already.
         *
         * @return null when the code can't be the TV's
         */
        internal fun secretFor(code: String, phone: X509Certificate, tv: X509Certificate): ByteArray? {
            if (code.length != CODE_LENGTH || !code.all { it.isHexDigit() }) return null
            val bytes = code.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val hash = MessageDigest.getInstance("SHA-256").run {
                for (certificate in listOf(phone, tv)) {
                    val key = certificate.publicKey as? RSAPublicKey ?: throw IOException("Not an RSA certificate")
                    update(key.modulus.unsignedBytes())
                    update(key.publicExponent.unsignedBytes())
                }
                update(bytes, 1, 2)
                digest()
            }
            return hash.takeIf { it[0] == bytes[0] }
        }

        fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

        private fun BigInteger.unsignedBytes(): ByteArray {
            val bytes = toByteArray()
            return if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
        }
    }
}
