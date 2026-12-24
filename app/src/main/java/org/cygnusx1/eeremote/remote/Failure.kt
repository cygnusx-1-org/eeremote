package org.cygnusx1.eeremote.remote

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

/** Why a connection failed, and with which address. */
data class Failure(val reason: Reason, val host: String) {
    /** [NotOnWifi] is the phone's own trouble: it's in no local network at all. The others are the connection's. */
    enum class Reason { NotOnWifi, TimedOut, Refused, Unreachable, TlsFailed, Broken }

    companion object {
        fun of(error: Throwable, host: String): Failure {
            val causes = generateSequence(error) { it.cause }.toList()
            val text = causes.joinToString { it.message.orEmpty() }.lowercase()
            val reason = when {
                causes.any { it is SocketTimeoutException } -> Reason.TimedOut
                causes.any { it is NoRouteToHostException } || "unreach" in text -> Reason.Unreachable
                "refused" in text -> Reason.Refused
                causes.any { it is ConnectException } -> Reason.Unreachable
                causes.any { it is SSLException } -> Reason.TlsFailed
                else -> Reason.Broken
            }
            return Failure(reason, host)
        }
    }
}
