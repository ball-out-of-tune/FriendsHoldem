package com.lanholdem.core.rules

import com.lanholdem.core.model.GameState
import com.lanholdem.core.model.Street

data class AmountRange(val minimum: Long, val maximum: Long) {
    init {
        require(minimum >= 0) { "Minimum cannot be negative" }
        require(maximum >= minimum) { "Maximum cannot be below minimum" }
    }
}

data class LegalActions(
    val canFold: Boolean = false,
    val canCheck: Boolean = false,
    /** Chips to add now; a short all-in call can be below the full amount to call. */
    val callAmount: Long? = null,
    /** Total street commitment after the action. */
    val betTo: AmountRange? = null,
    /** Total street commitment after the action. */
    val raiseTo: AmountRange? = null,
    /** Total street commitment after moving the entire remaining stack. */
    val allInTo: Long? = null,
) {
    init {
        require(callAmount == null || callAmount >= 0) { "Call amount cannot be negative" }
        require(allInTo == null || allInTo >= 0) { "All-in amount cannot be negative" }
    }

    companion object {
        fun calculate(state: GameState): LegalActions =
            state.actingSeat?.let { calculate(state, it) } ?: LegalActions()

        fun calculate(state: GameState, seat: Int): LegalActions {
            if (state.actingSeat != null && seat != state.actingSeat) return LegalActions()
            val player = state.players.firstOrNull { it.seat == seat } ?: return LegalActions()
            if (player.folded || player.allIn || player.stack == 0L ||
                state.street == Street.SHOWDOWN || state.street == Street.COMPLETE
            ) {
                return LegalActions()
            }
            val toCall = state.currentBet - player.committedThisStreet
            check(toCall >= 0) { "Player commitment exceeds current bet" }
            val maximumTo = Math.addExact(player.committedThisStreet, player.stack)
            val allInTo = maximumTo
            if (toCall == 0L) {
                val minimumAggressiveTo = Math.addExact(state.currentBet, state.minimumRaise)
                val aggressiveRange = if (maximumTo >= minimumAggressiveTo)
                    AmountRange(minimumAggressiveTo, maximumTo) else null
                return LegalActions(
                    canFold = true,
                    canCheck = true,
                    betTo = aggressiveRange.takeIf { state.currentBet == 0L },
                    raiseTo = aggressiveRange.takeIf { state.currentBet > 0L },
                    allInTo = allInTo,
                )
            }
            val minimumRaiseTo = Math.addExact(state.currentBet, state.minimumRaise)
            val raise = if (maximumTo >= minimumRaiseTo) AmountRange(minimumRaiseTo, maximumTo) else null
            return LegalActions(
                canFold = true,
                callAmount = minOf(toCall, player.stack),
                raiseTo = raise,
                allInTo = allInTo,
            )
        }
    }
}
