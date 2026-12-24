package org.cygnusx1.eeremote.remote

import java.security.cert.X509Certificate
import org.cygnusx1.eeremote.protocol.FoundTv

/** What's kept between starts. */
interface TvStore {
    /** The TV to connect to on opening the app, at the address it had the last time. */
    var lastTv: FoundTv?

    /** Whether the pad is the swipe pad. */
    var swipePad: Boolean

    /** The certificate of a paired TV, by the TV's name: its address changes with the network's mood. */
    fun certificateOf(tvName: String): X509Certificate?

    fun setCertificate(tvName: String, certificate: X509Certificate)
}
