package com.lanholdem.core.rules

import com.lanholdem.core.model.PotContribution
import com.lanholdem.core.model.SidePot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SidePotsTest {
    @Test fun `builds layered pots and returns an uncalled overage`() {
        val result = SidePotBuilder.build(listOf(
            PotContribution("short", 100),
            PotContribution("middle", 200),
            PotContribution("deep", 300),
        ))
        assertEquals(listOf(300L, 200L), result.pots.map { it.amount })
        assertEquals(setOf("short", "middle", "deep"), result.pots[0].eligiblePlayerIds)
        assertEquals(setOf("middle", "deep"), result.pots[1].eligiblePlayerIds)
        assertEquals(mapOf("deep" to 100L), result.refunds)
    }

    @Test fun `folded chips remain in pots but folded player is ineligible`() {
        val result = SidePotBuilder.build(listOf(
            PotContribution("a", 50),
            PotContribution("folded", 100, folded = true),
            PotContribution("c", 100),
        ))
        assertEquals(listOf(150L, 100L), result.pots.map { it.amount })
        assertEquals(setOf("a", "c"), result.pots[0].eligiblePlayerIds)
        assertEquals(setOf("c"), result.pots[1].eligiblePlayerIds)
    }

    @Test fun `settles pots independently and awards odd chip by table order`() {
        val pairAces = HandValue(HandCategory.ONE_PAIR, listOf(14, 10, 9, 8))
        val pairKings = HandValue(HandCategory.ONE_PAIR, listOf(13, 14, 10, 9))
        val pots = listOf(
            SidePot(301, setOf("a", "b", "c"), 100),
            SidePot(200, setOf("b", "c"), 200),
        )
        val result = SidePotSettler.settle(
            pots,
            mapOf("a" to pairAces, "b" to pairKings, "c" to pairAces),
            oddChipOrder = listOf("c", "a", "b"),
        )
        assertEquals(mapOf("c" to 351L, "a" to 150L), result.totalAwards)
        assertEquals(listOf("c", "a"), result.potAwards[0].winners)
        assertEquals(listOf("c"), result.potAwards[1].winners)
    }

    @Test fun `rejects negative and duplicate contributions`() {
        assertFailsWith<IllegalArgumentException> { PotContribution("a", -1) }
        assertFailsWith<IllegalArgumentException> {
            SidePotBuilder.build(listOf(PotContribution("a", 1), PotContribution("a", 2)))
        }
    }
}
