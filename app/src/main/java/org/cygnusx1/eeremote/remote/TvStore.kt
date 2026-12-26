package org.cygnusx1.eeremote.remote

import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.Paired
import org.cygnusx1.eeremote.protocol.TvKind

/** What a TV is known by when it isn't in the network, and so has no address. */
data class KnownTv(val name: String, val kind: TvKind)

/** What's kept between starts. */
interface TvStore {
    /** The TV to connect to on opening the app, at the address it had the last time. */
    var lastTv: FoundTv?

    /** Whether the pad is the swipe pad. */
    var swipePad: Boolean

    /** Whether the keys are in a notification too, which is also on the lock screen. */
    var controls: Boolean

    /** All the TVs there's a pairing with. */
    val pairedTvs: Set<KnownTv>

    /** What's kept of the pairing with a TV, by the TV's name and kind: its address changes with the network's mood. */
    fun pairingOf(tv: FoundTv): Paired?

    fun setPairing(tv: FoundTv, paired: Paired)
}
