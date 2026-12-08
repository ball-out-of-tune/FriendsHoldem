package com.lanholdem.core.rules

import com.lanholdem.core.model.PotContribution
import com.lanholdem.core.model.SidePot

data class PotBuildResult(
    val pots: List<SidePot>,
    /** Unmatched chips that were never called and must be returned. */
    val refunds: Map<String, Long>,
) {
    init {
        require(refunds.values.all { it >= 0 }) { "Refunds cannot be negative" }
    }
}

object SidePotBuilder {
    fun build(contributions: Collection<PotContribution>): PotBuildResult {
        require(contributions.map { it.playerId }.distinct().size == contributions.size) {
            "Each player must have exactly one contribution"
        }
        if (contributions.isEmpty()) return PotBuildResult(emptyList(), emptyMap())

        val levels = contributions.map { it.amount }.filter { it > 0 }.distinct().sorted()
        val pots = mutableListOf<SidePot>()
        val refunds = mutableMapOf<String, Long>()
        var previous = 0L
        for (level in levels) {
            val participants = contributions.filter { it.amount >= level }
            val width = level - previous
            val amount = Math.multiplyExact(width, participants.size.toLong())
            if (participants.size == 1) {
                val playerId = participants.single().playerId
                refunds[playerId] = Math.addExact(refunds[playerId] ?: 0L, amount)
            } else {
                val eligible = participants.filterNot { it.folded }.mapTo(linkedSetOf()) { it.playerId }
                require(eligible.isNotEmpty()) { "Every called pot layer needs an eligible player" }
                pots += SidePot(amount, eligible, level)
            }
            previous = level
        }
        return PotBuildResult(pots, refunds)
    }
}

data class PotAward(val pot: SidePot, val winners: List<String>, val awards: Map<String, Long>)
data class Settlement(val totalAwards: Map<String, Long>, val potAwards: List<PotAward>)

object SidePotSettler {
    /**
     * Settles each pot independently. [oddChipOrder] is ordered from first to receive an odd chip.
     * It should normally be clockwise from the first seat left of the dealer.
     */
    fun settle(
        pots: Collection<SidePot>,
        handValues: Map<String, HandValue>,
        oddChipOrder: List<String>,
    ): Settlement {
        require(oddChipOrder.distinct().size == oddChipOrder.size) { "Odd-chip order cannot contain duplicates" }
        val totals = linkedMapOf<String, Long>()
        val details = pots.map { pot ->
            val contenders = pot.eligiblePlayerIds.filter { it in handValues }
            val winners = if (contenders.size == 1) contenders else {
                require(contenders.isNotEmpty()) { "Missing hand values for eligible players" }
                val best = contenders.maxOf { handValues.getValue(it) }
                contenders.filter { handValues.getValue(it) == best }
            }
            val orderedWinners = (oddChipOrder.filter { it in winners } + winners.sorted().filterNot { it in oddChipOrder }).distinct()
            val share = pot.amount / winners.size
            var odd = pot.amount % winners.size
            val awards = linkedMapOf<String, Long>()
            for (winner in orderedWinners) {
                val award = Math.addExact(share, if (odd > 0) 1L else 0L)
                if (odd > 0) odd--
                awards[winner] = award
                totals[winner] = Math.addExact(totals[winner] ?: 0L, award)
            }
            PotAward(pot, orderedWinners, awards)
        }
        return Settlement(totals, details)
    }
}
