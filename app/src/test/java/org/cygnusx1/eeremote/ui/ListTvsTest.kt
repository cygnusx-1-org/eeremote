package org.cygnusx1.eeremote.ui

import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.TvKind
import org.cygnusx1.eeremote.remote.KnownTv
import org.junit.Assert.assertEquals
import org.junit.Test

class ListTvsTest {
    private val bedroom = FoundTv("Bedroom", "10.0.0.2", 6466)
    private val kitchen = FoundTv("kitchen", "10.0.0.3", 6466)
    private val livingRoom = FoundTv("Living Room", "10.0.0.4", 6466)

    private fun known(tv: FoundTv) = KnownTv(tv.name, tv.kind)

    private fun listed(tv: FoundTv) = ListedTv(tv.name, tv.kind, tv)

    private fun missing(tv: FoundTv) = ListedTv(tv.name, tv.kind, found = null)

    @Test
    fun `a paired TV keeps its place in the list while it's away`() {
        val paired = setOf(known(livingRoom), known(kitchen))
        assertEquals(listOf(listed(bedroom), listed(kitchen), listed(livingRoom)), listTvs(listOf(bedroom, kitchen, livingRoom), paired))
        assertEquals(listOf(listed(bedroom), missing(kitchen), listed(livingRoom)), listTvs(listOf(bedroom, livingRoom), paired))
        assertEquals(listOf(missing(kitchen), missing(livingRoom)), listTvs(emptyList(), paired))
    }

    @Test
    fun `a TV that was never paired is only there while it's found`() {
        assertEquals(listOf(listed(bedroom)), listTvs(listOf(bedroom), emptySet()))
        assertEquals(emptyList<ListedTv>(), listTvs(emptyList(), emptySet()))
    }

    @Test
    fun `two TVs of another kind with the same name don't stand in for each other, or swap places`() {
        val fireTv = bedroom.copy(host = "10.0.0.5", kind = TvKind.FireTv)
        val paired = setOf(known(fireTv), known(bedroom))
        assertEquals(listOf(listed(bedroom), missing(fireTv)), listTvs(listOf(bedroom), paired))
        assertEquals(listOf(missing(bedroom), listed(fireTv)), listTvs(listOf(fireTv), paired))
    }
}
