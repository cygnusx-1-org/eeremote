package org.cygnusx1.eeremote.remote

import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.Paired
import org.cygnusx1.eeremote.protocol.TvKind

/** Keeps what the phone would, for as long as the test runs. */
class MemoryStore : TvStore {
    private val pairings = HashMap<Pair<String, TvKind>, Paired>()
    override var lastTv: FoundTv? = null
    override var swipePad = false
    override var controls = true
    override val pairedTvs get() = pairings.keys.mapTo(HashSet()) { (name, kind) -> KnownTv(name, kind) }
    override fun pairingOf(tv: FoundTv) = pairings[tv.name to tv.kind]
    override fun setPairing(tv: FoundTv, paired: Paired) {
        pairings[tv.name to tv.kind] = paired
    }
}
