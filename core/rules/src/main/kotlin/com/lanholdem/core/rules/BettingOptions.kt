package com.lanholdem.core.rules

/** Shared, presentation-independent betting amounts for the player whose turn it is. */
data class BettingOptions(
    val currentBet: Long,
    /** Chips the player can put in to call; capped by a short stack. */
    val toCall: Long,
    /** Total street commitment for the smallest legal full bet or raise. */
    val minRaiseTo: Long?,
    /** Total street commitment for the largest legal full bet or raise. */
    val maxRaiseTo: Long?,
    /** Total street commitment after moving the player's remaining stack. */
    val allInTo: Long,
)

object BettingOptionsCalculator {
    /**
     * Calculates options for [actingSeat]. A non-acting or otherwise ineligible seat has no
     * full raise range, while its informational amounts remain available.
     */
    fun calculate(state: EngineState, actingSeat: Int): BettingOptions {
        val player = requireNotNull(state.players.firstOrNull { it.seat == actingSeat }) {
            "Unknown seat: $actingSeat"
        }
        val outstanding = (state.currentBet - player.streetBet).coerceAtLeast(0L)
        val allInTo = saturatingAdd(player.streetBet, player.stack)
        val eligible = state.phase == HandPhase.BETTING &&
            state.actingSeat == actingSeat && !player.folded && !player.allIn && player.stack > 0L
        val minimumTo = saturatingAdd(state.currentBet, state.lastFullRaise)
        val hasFullRange = eligible && actingSeat !in state.raiseBlocked &&
            minimumTo > state.currentBet && allInTo >= minimumTo

        return BettingOptions(
            currentBet = state.currentBet,
            toCall = minOf(outstanding, player.stack),
            minRaiseTo = minimumTo.takeIf { hasFullRange },
            maxRaiseTo = allInTo.takeIf { hasFullRange },
            allInTo = allInTo,
        )
    }

    /**
     * Returns a quick full-bet/full-raise target based on a displayed-pot percentage.
     * Supported UI presets are 33, 66 and 100.
     */
    fun quickAmountTo(state: EngineState, actingSeat: Int, percent: Int): Long? {
        require(percent == 33 || percent == 66 || percent == 100) { "Unsupported pot percentage: $percent" }
        val options = calculate(state, actingSeat)
        val minimum = options.minRaiseTo ?: return null
        val maximum = options.maxRaiseTo ?: return null
        val increment = roundedPercentage(state.pot, percent)
        val rawTo = if (options.currentBet > 0L) {
            saturatingAdd(options.currentBet, increment)
        } else {
            increment
        }
        return rawTo.coerceIn(minimum, maximum)
    }

    fun pot33AmountTo(state: EngineState, actingSeat: Int): Long? = quickAmountTo(state, actingSeat, 33)
    fun pot66AmountTo(state: EngineState, actingSeat: Int): Long? = quickAmountTo(state, actingSeat, 66)
    fun pot100AmountTo(state: EngineState, actingSeat: Int): Long? = quickAmountTo(state, actingSeat, 100)

    private fun roundedPercentage(value: Long, percent: Int): Long {
        require(value >= 0L)
        val whole = saturatingMultiply(value / 100L, percent.toLong())
        val remainderProduct = (value % 100L) * percent
        val fractional = remainderProduct / 100L
        val rounded = fractional + if (remainderProduct % 100L >= 50L) 1L else 0L
        return saturatingAdd(whole, rounded)
    }

    private fun saturatingMultiply(left: Long, right: Long): Long =
        try {
            Math.multiplyExact(left, right)
        } catch (_: ArithmeticException) {
            Long.MAX_VALUE
        }

    private fun saturatingAdd(left: Long, right: Long): Long =
        try {
            Math.addExact(left, right)
        } catch (_: ArithmeticException) {
            Long.MAX_VALUE
        }
}

/** Deterministic action used when an acting player's deadline expires. */
object TimeoutPolicy {
    fun choose(state: EngineState, actingSeat: Int = state.actingSeat ?: -1): EngineAction =
        if ("CHECK" in PokerEngine.legalActions(state, actingSeat)) EngineAction.Check else EngineAction.Fold
}
