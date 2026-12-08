package com.lanholdem.core.model

enum class Street { PRE_FLOP, FLOP, TURN, RIVER, SHOWDOWN, COMPLETE }

sealed interface Action {
    data object Fold : Action
    data object Check : Action
    data class Call(val amount: Long) : Action {
        init { require(amount >= 0) { "Call amount cannot be negative" } }
    }
    data class BetTo(val amount: Long) : Action {
        init { require(amount >= 0) { "Bet amount cannot be negative" } }
    }
    data class RaiseTo(val amount: Long) : Action {
        init { require(amount >= 0) { "Raise amount cannot be negative" } }
    }
    data class AllIn(val amount: Long) : Action {
        init { require(amount >= 0) { "All-in amount cannot be negative" } }
    }
}

data class PlayerState(
    val id: String,
    val seat: Int,
    val stack: Long,
    val committedThisStreet: Long = 0,
    val committedTotal: Long = 0,
    val folded: Boolean = false,
    val allIn: Boolean = false,
    val holeCards: List<Card> = emptyList(),
) {
    init {
        require(id.isNotBlank()) { "Player id cannot be blank" }
        require(seat >= 0) { "Seat cannot be negative" }
        require(stack >= 0) { "Stack cannot be negative" }
        require(committedThisStreet >= 0) { "Street commitment cannot be negative" }
        require(committedTotal >= 0) { "Total commitment cannot be negative" }
        require(committedThisStreet <= committedTotal) { "Street commitment cannot exceed total commitment" }
        require(holeCards.size <= 2) { "A player can have at most two hole cards" }
        require(holeCards.distinct().size == holeCards.size) { "Hole cards must be unique" }
        require(!(folded && allIn)) { "A folded player cannot be marked all-in" }
        require(!allIn || stack == 0L) { "An all-in player must have zero stack" }
    }
}

data class GameState(
    val players: List<PlayerState>,
    val dealerSeat: Int,
    val street: Street = Street.PRE_FLOP,
    val board: List<Card> = emptyList(),
    val currentBet: Long = 0,
    val minimumRaise: Long,
    val actingSeat: Int? = null,
) {
    init {
        require(players.size in 2..9) { "Hold'em requires 2 to 9 players" }
        require(players.map { it.id }.distinct().size == players.size) { "Player ids must be unique" }
        require(players.map { it.seat }.distinct().size == players.size) { "Player seats must be unique" }
        require(dealerSeat in players.map { it.seat }) { "Dealer must occupy a player seat" }
        require(board.size <= 5) { "The board can contain at most five cards" }
        require(board.distinct().size == board.size) { "Board cards must be unique" }
        require((board + players.flatMap { it.holeCards }).distinct().size == board.size + players.sumOf { it.holeCards.size }) {
            "Known cards must be unique"
        }
        require(currentBet >= 0) { "Current bet cannot be negative" }
        require(minimumRaise > 0) { "Minimum raise must be positive" }
        require(currentBet >= players.maxOf { it.committedThisStreet }) { "Current bet cannot be below a player's commitment" }
        require(actingSeat == null || actingSeat in players.map { it.seat }) { "Acting seat must be occupied" }
    }
}

data class PotContribution(val playerId: String, val amount: Long, val folded: Boolean = false) {
    init {
        require(playerId.isNotBlank()) { "Player id cannot be blank" }
        require(amount >= 0) { "Contribution cannot be negative" }
    }
}

data class SidePot(
    val amount: Long,
    val eligiblePlayerIds: Set<String>,
    val contributionCap: Long,
) {
    init {
        require(amount >= 0) { "Pot amount cannot be negative" }
        require(contributionCap > 0) { "Contribution cap must be positive" }
        require(eligiblePlayerIds.isNotEmpty()) { "A pot must have at least one eligible player" }
    }
}
