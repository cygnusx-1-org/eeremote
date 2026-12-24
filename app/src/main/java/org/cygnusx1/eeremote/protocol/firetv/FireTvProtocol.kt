package org.cygnusx1.eeremote.protocol.firetv

import java.io.IOException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.Paired
import org.cygnusx1.eeremote.protocol.SocketMaker
import org.cygnusx1.eeremote.protocol.TvConnection
import org.cygnusx1.eeremote.protocol.TvProtocol
import org.cygnusx1.eeremote.protocol.WrongCodeException
import org.cygnusx1.eeremote.protocol.isRefused
import org.cygnusx1.eeremote.protocol.withTlsConnection

/**
 * Fire TV, by the remote service of Amazon's own app: see docs/PROTOCOL-FIRETV.md.
 *
 * @param phoneName what the TV calls the phone
 * @param maker who has signed the certificate of every Fire TV
 * @param tvs searches the network for as long as it's collected
 */
class FireTvProtocol(
    private val sockets: SocketMaker, private val phoneName: String, private val ports: FireTvPorts = FireTvPorts(),
    private val maker: X509Certificate = AMAZON, private val tvs: () -> Flow<List<FoundTv>> = { emptyFlow() },
) : TvProtocol {
    /** By the TV's name */
    private val held = ConcurrentHashMap<String, MutableSet<FireTvKey>>()

    override fun connection(tv: FoundTv, paired: Paired): TvConnection = FireTvConnection(
        sockets, tv, ports, paired, maker, held.getOrPut(tv.name) { ConcurrentHashMap.newKeySet() },
        announced = { tvs().mapNotNull { found -> found.find(tv::isSameAs) }.firstOrNull() },
    )

    override suspend fun pair(tv: FoundTv, askCode: suspend () -> String): Paired {
        // The user is in front of the TV and wants to see the code, so there's no harm in waking it
        withContext(Dispatchers.IO) { Dial(sockets, tv.host, ports.wake).wake() }
        val certificate = showCode(tv)
        val code = try {
            askCode()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { withTimeoutOrNull(HIDES_WITHIN) { hideCode(tv, certificate) } }
            throw e
        }
        repeat(MOST_TRIES) {
            val answer = request(tv, certificate) { post("/v1/FireTV/pin/verify", Json.write("pin", code)) }
            if (!answer.isOk) throw IOException("The TV refused the pairing: ${answer.status}")
            when (val token = Json.read(answer.body)["description"].orEmpty()) {
                "" -> throw WrongCodeException()
                // The code is right, and the token isn't there yet
                "OK" -> delay(TOKEN_PAUSE)
                else -> {
                    // It goes into a header
                    if (!token.all { it in '!'..'~' }) throw IOException("The TV's token can't be used")
                    return Paired(certificate, token)
                }
            }
        }
        throw IOException("The TV gave no token")
    }

    /** @return the TV's certificate */
    private suspend fun showCode(tv: FoundTv): X509Certificate {
        var tries = 0
        while (true) {
            try {
                return withTlsConnection(sockets, tv.host, tv.port, identity = null, expected = null, ANSWER_TIMEOUT, maker) { connection ->
                    val answer = FireTvApi(connection.socket, tv.host, tv.port, token = null)
                        .post("/v1/FireTV/pin/display", Json.write("friendlyName", phoneName))
                    if (!answer.isOk) throw IOException("The TV shows no code: ${answer.status}")
                    connection.tvCertificate
                }
            } catch (e: IOException) {
                // The remote service is only just starting
                if (!e.isRefused() || ++tries == STARTS_WITHIN) throw e
                delay(START_STEP)
            }
        }
    }

    private suspend fun hideCode(tv: FoundTv, certificate: X509Certificate) {
        try {
            request(tv, certificate) { post("/v1/FireTV/pin/verify", Json.write("pin", "-1")) }
        } catch (e: IOException) {
            // It goes away by itself after some minutes
        }
    }

    private suspend fun request(tv: FoundTv, certificate: X509Certificate, send: FireTvApi.() -> HttpAnswer): HttpAnswer =
        withTlsConnection(sockets, tv.host, tv.port, identity = null, certificate, ANSWER_TIMEOUT, maker) { connection ->
            FireTvApi(connection.socket, tv.host, tv.port, token = null).send()
        }

    companion object {
        /** Whether there's a Fire TV at [host]. Asking doesn't wake it. */
        suspend fun isFireTv(sockets: SocketMaker, host: String, ports: FireTvPorts = FireTvPorts()) =
            withContext(Dispatchers.IO) { Dial(sockets, host, ports.wake).isThere() }

        private const val ANSWER_TIMEOUT = 5_000
        private const val HIDES_WITHIN = 3_000L
        private const val MOST_TRIES = 4
        private const val TOKEN_PAUSE = 1_000L
        private const val START_STEP = 200L

        /** In steps, which are 6 seconds */
        private const val STARTS_WITHIN = 30

        /** Amazon's certificate for the remote service of all Fire TVs, which shows it itself. Valid until 2040. */
        private val AMAZON: X509Certificate by lazy {
            val encoded = """
                -----BEGIN CERTIFICATE-----
                MIICGDCCAb6gAwIBAgIQMCbLRSMSZeJ8CrNo77s8HzAKBggqhkjOPQQDAjBsMQsw
                CQYDVQQGEwJVUzEPMA0GA1UECgwGQW1hem9uMRAwDgYDVQQLDAdMYWIgMTI2MQ4w
                DAYDVQQIDAVUZXhhczEZMBcGA1UEAwwQVHVybnN0aWxlIFNlcnZlcjEPMA0GA1UE
                BwwGQXVzdGluMB4XDTIwMDkyOTAwNTYzMloXDTQwMDkyOTAxNTYzMlowbDELMAkG
                A1UEBhMCVVMxDzANBgNVBAoMBkFtYXpvbjEQMA4GA1UECwwHTGFiIDEyNjEOMAwG
                A1UECAwFVGV4YXMxGTAXBgNVBAMMEFR1cm5zdGlsZSBTZXJ2ZXIxDzANBgNVBAcM
                BkF1c3RpbjBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABIpSQp54uGLOXZSLqFrX
                YRr9FQfr7NLLIuBAwjuqd3UmoRGaNSmwWkK76l0x5X51Wpl61SEAg19SmxQsIK39
                njmjQjBAMA8GA1UdEwEB/wQFMAMBAf8wHQYDVR0OBBYEFCQD+GE4x4I+++GOe4LI
                Dfn9cRqvMA4GA1UdDwEB/wQEAwIBhjAKBggqhkjOPQQDAgNIADBFAiAlhAjUdehX
                shT/1YGqirPCKDdcdkOSd0zoQIz+0CNeiQIhAM+zsJV1s09va971oxmvA1N4c7Uj
                FIW4fxlgaJwQD+Jl
                -----END CERTIFICATE-----
            """.trimIndent()
            CertificateFactory.getInstance("X.509").generateCertificate(encoded.byteInputStream()) as X509Certificate
        }
    }
}
