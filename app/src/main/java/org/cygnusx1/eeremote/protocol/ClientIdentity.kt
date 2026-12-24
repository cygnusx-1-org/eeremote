package org.cygnusx1.eeremote.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.UUID

/** The phone's key and certificate. A TV knows a paired phone by them, so they last as long as the app is installed. */
class ClientIdentity(val key: PrivateKey, val certificate: X509Certificate) {
    companion object {
        private const val ALIAS = "remote"

        // Only keeps the format happy: the file is in the app's private folder, like any other secret of an app
        private val PASSWORD = "eeremote".toCharArray()

        /** Reads the identity in [file], or makes one and keeps it there. [device] only describes the phone. */
        fun load(file: File, device: String): ClientIdentity = read(file) ?: create(device).also {
            try {
                it.write(file)
            } catch (e: IOException) {
                // A full storage: the remote works now, and the TVs have to be paired again on the next start
            }
        }

        fun create(device: String): ClientIdentity {
            val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            return ClientIdentity(keys.private, SelfSignedCertificate.create(keys, "atvremote/${UUID.randomUUID()}", device))
        }

        private fun read(file: File): ClientIdentity? {
            if (!file.exists()) return null
            return try {
                val store = KeyStore.getInstance("PKCS12")
                file.inputStream().use { store.load(it, PASSWORD) }
                val key = store.getKey(ALIAS, PASSWORD) as? PrivateKey
                val certificate = store.getCertificate(ALIAS) as? X509Certificate
                if (key != null && certificate != null) ClientIdentity(key, certificate) else null
            } catch (e: IOException) {
                null // A damaged file: the TVs have to be paired again, which beats an app that can't be used
            } catch (e: GeneralSecurityException) {
                null
            }
        }
    }

    private fun write(file: File) {
        val store = KeyStore.getInstance("PKCS12")
        store.load(null, null)
        store.setKeyEntry(ALIAS, key, PASSWORD, arrayOf(certificate))
        val temporary = File(file.path + ".new")
        temporary.outputStream().use { store.store(it, PASSWORD) }
        if (!temporary.renameTo(file)) throw IOException("Can't write $file")
    }
}

/** Writes an X.509 certificate signed with its own key. Android has no public API for it outside its key store. */
internal object SelfSignedCertificate {
    private const val SEQUENCE = 0x30
    private const val SET = 0x31
    private const val UTF8_STRING = 0x0C
    private const val PRINTABLE_STRING = 0x13
    private const val UTC_TIME = 0x17
    private const val GENERALIZED_TIME = 0x18
    private const val INTEGER = 0x02
    private const val BIT_STRING = 0x03
    private const val OCTET_STRING = 0x04
    private const val VERSION = 0xA0
    private const val EXTENSIONS = 0xA3

    private val SHA256_WITH_RSA = der(SEQUENCE, oid(0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x0B), byteArrayOf(0x05, 0x00))
    private val COMMON_NAME = oid(0x55, 0x04, 0x03)
    private val DN_QUALIFIER = oid(0x55, 0x04, 0x2E)
    private val TRUE = byteArrayOf(0x01, 0x01, 0xFF.toByte())

    fun create(keys: KeyPair, commonName: String, qualifier: String): X509Certificate {
        // TVs look for "CN=atvremote/" or a qualifier in the name to tell a remote's certificate from any other
        val name = der(
            SEQUENCE,
            der(SET, der(SEQUENCE, COMMON_NAME, der(UTF8_STRING, commonName.toByteArray()))),
            der(SET, der(SEQUENCE, DN_QUALIFIER, der(PRINTABLE_STRING, printable(qualifier).toByteArray()))),
        )
        val body = der(
            SEQUENCE,
            der(VERSION, der(INTEGER, byteArrayOf(2))),
            der(INTEGER, BigInteger.valueOf(System.currentTimeMillis()).toByteArray()),
            SHA256_WITH_RSA,
            name,
            // From long ago, so it's valid on a TV whose clock hasn't been set yet
            der(SEQUENCE, der(UTC_TIME, "090101000000Z".toByteArray()), der(GENERALIZED_TIME, "20990101000000Z".toByteArray())),
            name,
            keys.public.encoded,
            der(
                EXTENSIONS,
                der(
                    SEQUENCE,
                    // Basic constraints: not an authority
                    der(SEQUENCE, oid(0x55, 0x1D, 0x13), TRUE, der(OCTET_STRING, der(SEQUENCE))),
                    // Key usage: digital signature, key encipherment
                    der(SEQUENCE, oid(0x55, 0x1D, 0x0F), TRUE, der(OCTET_STRING, der(BIT_STRING, byteArrayOf(5, 0xA0.toByte())))),
                    // Extended key usage: client authentication
                    der(SEQUENCE, oid(0x55, 0x1D, 0x25), der(OCTET_STRING, der(SEQUENCE, oid(0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x02)))),
                ),
            ),
        )
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(keys.private)
            update(body)
        }.sign()
        val certificate = der(SEQUENCE, body, SHA256_WITH_RSA, der(BIT_STRING, byteArrayOf(0) + signature))
        return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certificate)) as X509Certificate
    }

    private fun printable(text: String) = text.map { if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in " '()+,-./:=?") it else '-' }
        .joinToString("").ifBlank { "phone" }

    private fun oid(vararg content: Int) = der(0x06, ByteArray(content.size) { content[it].toByte() })

    private fun der(tag: Int, vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val length = parts.sumOf { it.size }
        out.write(tag)
        if (length < 0x80) {
            out.write(length)
        } else {
            val bytes = BigInteger.valueOf(length.toLong()).toByteArray().dropWhile { it == 0.toByte() }
            out.write(0x80 or bytes.size)
            bytes.forEach { out.write(it.toInt()) }
        }
        parts.forEach { out.write(it, 0, it.size) }
        return out.toByteArray()
    }
}
