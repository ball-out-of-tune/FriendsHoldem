package com.lanholdem.core.rules

/** Conservative deterministic bot used only for local deal/rules testing. */
object TestBotPolicy {
    fun choose(state: EngineState, playerId: String): EngineAction? {
        if (state.phase != HandPhase.BETTING) return null
        val player = state.players.firstOrNull { it.id == playerId } ?: return null
        if (player.seat != state.actingSeat || player.folded || player.allIn) return null
        val legal = PokerEngine.legalActions(state, player.seat)
        val toCall = state.currentBet - player.streetBet
        return when {
            "CHECK" in legal -> EngineAction.Check
            "CALL" in legal && toCall <= player.stack / 3 -> EngineAction.Call
            "FOLD" in legal -> EngineAction.Fold
            "ALL_IN" in legal -> EngineAction.AllIn
            else -> null
        }
    }
}
