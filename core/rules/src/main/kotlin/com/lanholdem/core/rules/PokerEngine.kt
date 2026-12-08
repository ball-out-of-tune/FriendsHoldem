package com.lanholdem.core.rules

import com.lanholdem.core.model.Card
import com.lanholdem.core.model.PotContribution
import com.lanholdem.core.model.Rank
import com.lanholdem.core.model.Street
import com.lanholdem.core.model.Suit
import java.security.SecureRandom

data class TablePlayer(val id: String, val nickname: String, val seat: Int, val chips: Long) {
    init { require(id.isNotBlank() && nickname.isNotBlank()); require(seat >= 0); require(chips >= 0) }
}

data class HandPlayer(
    val id: String,
    val nickname: String,
    val seat: Int,
    val stack: Long,
    val streetBet: Long = 0,
    val totalBet: Long = 0,
    val cards: List<Card> = emptyList(),
    val folded: Boolean = false,
    val allIn: Boolean = false,
) {
    init {
        require(stack >= 0 && streetBet >= 0 && totalBet >= streetBet)
        require(cards.size <= 2)
    }
}

enum class HandPhase { BETTING, COMPLETE }

data class EngineState(
    val handNumber: Long,
    val players: List<HandPlayer>,
    val dealerSeat: Int,
    val smallBlind: Long,
    val bigBlind: Long,
    val street: Street,
    val board: List<Card>,
    val remainingDeck: List<Card>,
    val currentBet: Long,
    val lastFullRaise: Long,
    val actingSeat: Int?,
    val needsAction: Set<Int>,
    val raiseBlocked: Set<Int> = emptySet(),
    val phase: HandPhase = HandPhase.BETTING,
    val winners: Set<String> = emptySet(),
) {
    val pot: Long
        get() = players.fold(0L) { total, player ->
            if (Long.MAX_VALUE - total < player.totalBet) Long.MAX_VALUE else total + player.totalBet
        }
}

sealed interface EngineAction {
    data object Fold : EngineAction
    data object Check : EngineAction
    data object Call : EngineAction
    data class RaiseTo(val amount: Long) : EngineAction
    data object AllIn : EngineAction
}

fun actionAmountToBeforeAdvance(state: EngineState, seat: Int, action: EngineAction): Long {
    val player = state.players.first { it.seat == seat }
    val allInTo = if (Long.MAX_VALUE - player.streetBet < player.stack) {
        Long.MAX_VALUE
    } else {
        player.streetBet + player.stack
    }
    return when (action) {
        EngineAction.Fold, EngineAction.Check -> player.streetBet
        EngineAction.Call -> minOf(state.currentBet, allInTo)
        is EngineAction.RaiseTo -> action.amount
        EngineAction.AllIn -> allInTo
    }
}

object PokerEngine {
    fun secureDeck(): List<Card> = buildList {
        Suit.entries.forEach { suit -> Rank.entries.forEach { rank -> add(Card(rank, suit)) } }
    }.toMutableList().also { cards ->
        val random = SecureRandom()
        for (index in cards.lastIndex downTo 1) {
            val swap = random.nextInt(index + 1)
            val value = cards[index]; cards[index] = cards[swap]; cards[swap] = value
        }
    }

    fun startHand(
        players: List<TablePlayer>,
        smallBlind: Long,
        bigBlind: Long,
        previousDealerSeat: Int? = null,
        handNumber: Long = 1,
        deck: List<Card> = secureDeck(),
    ): EngineState {
        require(players.size in 2..9)
        require(players.map { it.seat }.distinct().size == players.size)
        require(players.map { it.id }.distinct().size == players.size)
        require(smallBlind > 0 && bigBlind >= smallBlind)
        require(players.all { it.chips > 0 })
        require(deck.size == 52 && deck.distinct().size == 52)
        val seats = players.map { it.seat }.sorted()
        val dealer = previousDealerSeat?.let { nextSeat(seats, it) } ?: seats.first()
        val dealOrder = circularSeats(seats, nextSeat(seats, dealer))
        var cursor = 0
        val cardsBySeat = seats.associateWith { mutableListOf<Card>() }
        repeat(2) { dealOrder.forEach { cardsBySeat.getValue(it) += deck[cursor++] } }
        var handPlayers = players.sortedBy { it.seat }.map {
            HandPlayer(it.id, it.nickname, it.seat, it.chips, cards = cardsBySeat.getValue(it.seat))
        }
        val blinds = TableOrder.blindSeats(seats, dealer)
        fun postBlind(seat: Int, amount: Long) {
            handPlayers = handPlayers.map { player ->
                if (player.seat != seat) player else {
                    val paid = minOf(amount, player.stack)
                    player.copy(
                        stack = player.stack - paid,
                        streetBet = paid,
                        totalBet = paid,
                        allIn = player.stack == paid,
                    )
                }
            }
        }
        postBlind(blinds.smallBlindSeat, smallBlind)
        postBlind(blinds.bigBlindSeat, bigBlind)
        val currentBet = handPlayers.maxOf { it.streetBet }
        val actionable = handPlayers.filterNot { it.allIn }.mapTo(linkedSetOf()) { it.seat }
        val preferred = TableOrder.preFlopFirstToAct(seats, dealer)
        val acting = nextInSet(seats, preferred, actionable, includeStart = true)
        return EngineState(
            handNumber, handPlayers, dealer, smallBlind, bigBlind, Street.PRE_FLOP,
            emptyList(), deck.drop(cursor), currentBet, bigBlind, acting, actionable,
        ).advanceIfRequired()
    }

    fun legalActions(state: EngineState, seat: Int = state.actingSeat ?: -1): Set<String> {
        if (state.phase != HandPhase.BETTING || seat != state.actingSeat) return emptySet()
        val player = state.players.first { it.seat == seat }
        val toCall = state.currentBet - player.streetBet
        return buildSet {
            add("FOLD")
            if (toCall == 0L) add("CHECK") else add("CALL")
            val options = BettingOptionsCalculator.calculate(state, seat)
            if (options.minRaiseTo != null) {
                if (state.currentBet == 0L) add("BET") else add("RAISE")
            }
            add("ALL_IN")
        }
    }

    fun act(state: EngineState, seat: Int, action: EngineAction): EngineState {
        require(state.phase == HandPhase.BETTING && seat == state.actingSeat) { "Not this seat's turn" }
        val player = state.players.first { it.seat == seat }
        require(!player.folded && !player.allIn)
        val toCall = state.currentBet - player.streetBet
        var players = state.players
        var currentBet = state.currentBet
        var lastRaise = state.lastFullRaise
        var needs = state.needsAction - seat
        var blocked = state.raiseBlocked - seat
        var fullRaise = false
        var shortRaise = false

        fun update(transform: (HandPlayer) -> HandPlayer) {
            players = players.map { if (it.seat == seat) transform(it) else it }
        }
        fun payTo(amountTo: Long) {
            require(amountTo >= player.streetBet)
            val paid = amountTo - player.streetBet
            require(paid <= player.stack)
            update { it.copy(stack = it.stack - paid, streetBet = amountTo, totalBet = Math.addExact(it.totalBet, paid), allIn = it.stack == paid) }
        }

        when (action) {
            EngineAction.Fold -> update { it.copy(folded = true) }
            EngineAction.Check -> require(toCall == 0L) { "Cannot check facing a bet" }
            EngineAction.Call -> payTo(player.streetBet + minOf(toCall, player.stack))
            is EngineAction.RaiseTo -> {
                require(seat !in state.raiseBlocked) { "Raising is not reopened for this seat" }
                val maxTo = player.streetBet + player.stack
                require(action.amount in (state.currentBet + state.lastFullRaise)..maxTo) { "Raise is below minimum or above stack" }
                val increment = action.amount - state.currentBet
                payTo(action.amount)
                currentBet = action.amount
                lastRaise = increment
                fullRaise = true
            }
            EngineAction.AllIn -> {
                val amountTo = player.streetBet + player.stack
                require(player.stack > 0)
                payTo(amountTo)
                if (amountTo > state.currentBet) {
                    val increment = amountTo - state.currentBet
                    currentBet = amountTo
                    if (increment >= state.lastFullRaise) {
                        lastRaise = increment; fullRaise = true
                    } else shortRaise = true
                }
            }
        }

        val live = players.filter { !it.folded }
        if (live.size == 1) return awardUncontested(state.copy(players = players, actingSeat = null, needsAction = emptySet()), live.single().id)
        val actionable = players.filter { !it.folded && !it.allIn }.map { it.seat }.toSet()
        if (fullRaise) {
            needs = actionable - seat
            blocked = emptySet()
        } else if (shortRaise) {
            val previouslyActed = actionable - state.needsAction
            val mustRespond = players.filter { it.seat in actionable && it.streetBet < currentBet }.map { it.seat }.toSet()
            needs = (needs + mustRespond) - seat
            blocked = blocked + (previouslyActed intersect mustRespond)
        }
        needs = needs.filterTo(linkedSetOf()) { candidate ->
            val value = players.first { it.seat == candidate }
            !value.folded && !value.allIn && (candidate in needs || value.streetBet < currentBet)
        }
        val seats = players.map { it.seat }.sorted()
        val acting = nextInSet(seats, seat, needs, includeStart = false)
        return state.copy(
            players = players, currentBet = currentBet, lastFullRaise = lastRaise,
            actingSeat = acting, needsAction = needs, raiseBlocked = blocked,
        ).advanceIfRequired()
    }

    fun forceFold(state: EngineState, seat: Int): EngineState {
        val player = requireNotNull(state.players.firstOrNull { it.seat == seat }) { "Unknown seat" }
        if (player.folded) return state
        require(state.phase == HandPhase.BETTING) { "Hand is not in progress" }

        val players = state.players.map {
            if (it.seat == seat) it.copy(folded = true) else it
        }
        val live = players.filterNot { it.folded }
        if (live.size == 1) {
            return awardUncontested(
                state.copy(
                    players = players,
                    actingSeat = null,
                    needsAction = emptySet(),
                    raiseBlocked = state.raiseBlocked - seat,
                ),
                live.single().id,
            )
        }

        val needs = state.needsAction - seat
        val acting = if (state.actingSeat == seat) {
            nextInSet(state.players.map { it.seat }.sorted(), seat, needs, includeStart = false)
        } else {
            state.actingSeat
        }
        return state.copy(
            players = players,
            actingSeat = acting,
            needsAction = needs,
            raiseBlocked = state.raiseBlocked - seat,
        ).advanceIfRequired()
    }

    private fun EngineState.advanceIfRequired(): EngineState {
        var state = this
        while (state.phase == HandPhase.BETTING && (state.needsAction.isEmpty() || state.actingSeat == null)) {
            if (state.street == Street.RIVER) return showdown(state)
            val (nextStreet, boardCount) = when (state.street) {
                Street.PRE_FLOP -> Street.FLOP to 3
                Street.FLOP -> Street.TURN to 1
                Street.TURN -> Street.RIVER to 1
                else -> return showdown(state)
            }
            require(state.remainingDeck.size >= boardCount + 1)
            val newBoard = state.board + state.remainingDeck.drop(1).take(boardCount)
            val newDeck = state.remainingDeck.drop(boardCount + 1)
            val players = state.players.map { it.copy(streetBet = 0) }
            val actionable = players.filter { !it.folded && !it.allIn }.mapTo(linkedSetOf()) { it.seat }
            val seats = players.filter { !it.folded }.map { it.seat }.sorted()
            val preferred = nextSeat(seats, state.dealerSeat)
            val acting = nextInSet(seats, preferred, actionable, includeStart = true)
            state = state.copy(
                players = players, street = nextStreet, board = newBoard, remainingDeck = newDeck,
                currentBet = 0, lastFullRaise = state.bigBlind, actingSeat = acting,
                needsAction = actionable, raiseBlocked = emptySet(),
            )
        }
        return state
    }

    private fun showdown(state: EngineState): EngineState {
        val build = SidePotBuilder.build(state.players.map { PotContribution(it.id, it.totalBet, it.folded) })
        val values = state.players.filterNot { it.folded }.associate { it.id to HandEvaluator.evaluate(it.cards + state.board) }
        val seats = circularSeats(state.players.map { it.seat }.sorted(), nextSeat(state.players.map { it.seat }.sorted(), state.dealerSeat))
        val oddOrder = seats.mapNotNull { seat -> state.players.firstOrNull { it.seat == seat }?.id }
        val settlement = SidePotSettler.settle(build.pots, values, oddOrder)
        val awards = settlement.totalAwards.toMutableMap()
        build.refunds.forEach { (id, amount) -> awards[id] = Math.addExact(awards[id] ?: 0, amount) }
        val players = state.players.map { it.copy(stack = Math.addExact(it.stack, awards[it.id] ?: 0), streetBet = 0) }
        return state.copy(
            players = players, street = Street.COMPLETE, currentBet = 0, actingSeat = null,
            needsAction = emptySet(), raiseBlocked = emptySet(), phase = HandPhase.COMPLETE,
            winners = awards.filterValues { it > 0 }.keys,
        )
    }

    private fun awardUncontested(state: EngineState, winnerId: String): EngineState {
        val pot = state.players.sumOf { it.totalBet }
        return state.copy(
            players = state.players.map { if (it.id == winnerId) it.copy(stack = Math.addExact(it.stack, pot), streetBet = 0) else it.copy(streetBet = 0) },
            street = Street.COMPLETE, currentBet = 0, actingSeat = null, needsAction = emptySet(),
            raiseBlocked = emptySet(), phase = HandPhase.COMPLETE, winners = setOf(winnerId),
        )
    }

    private fun nextSeat(seats: List<Int>, from: Int): Int {
        val greater = seats.firstOrNull { it > from }
        return greater ?: seats.first()
    }

    private fun circularSeats(seats: List<Int>, first: Int): List<Int> {
        val index = seats.indexOf(first)
        return List(seats.size) { seats[(index + it) % seats.size] }
    }

    private fun nextInSet(seats: List<Int>, from: Int, candidates: Set<Int>, includeStart: Boolean): Int? {
        if (candidates.isEmpty()) return null
        val start = seats.indexOf(from).let { if (it >= 0) it else 0 }
        for (offset in (if (includeStart) 0 else 1)..seats.size) {
            val seat = seats[(start + offset) % seats.size]
            if (seat in candidates) return seat
        }
        return null
    }
}
