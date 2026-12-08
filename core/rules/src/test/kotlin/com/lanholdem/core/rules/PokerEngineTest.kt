package com.lanholdem.core.rules

import com.lanholdem.core.model.Street
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PokerEngineTest {
    private val players = listOf(
        TablePlayer("a", "Ada", 0, 100),
        TablePlayer("b", "Ben", 1, 100),
    )

    @Test fun `heads up posts blinds and dealer acts first`() {
        val state = PokerEngine.startHand(players, 5, 10)
        assertEquals(0, state.dealerSeat)
        assertEquals(0, state.actingSeat)
        assertEquals(5, state.players.first { it.seat == 0 }.streetBet)
        assertEquals(10, state.players.first { it.seat == 1 }.streetBet)
        assertEquals(setOf("FOLD", "CALL", "RAISE", "ALL_IN"), PokerEngine.legalActions(state))
    }

    @Test fun `fold awards all committed chips without revealing board`() {
        val state = PokerEngine.startHand(players, 5, 10)
        val complete = PokerEngine.act(state, 0, EngineAction.Fold)
        assertEquals(HandPhase.COMPLETE, complete.phase)
        assertEquals(emptyList(), complete.board)
        assertEquals(setOf("b"), complete.winners)
        assertEquals(200, complete.players.sumOf { it.stack })
        assertEquals(105, complete.players.first { it.id == "b" }.stack)
    }

    @Test fun `two all ins run board and conserve chips`() {
        var state = PokerEngine.startHand(players, 5, 10)
        state = PokerEngine.act(state, 0, EngineAction.AllIn)
        state = PokerEngine.act(state, 1, EngineAction.Call)
        assertEquals(HandPhase.COMPLETE, state.phase)
        assertEquals(Street.COMPLETE, state.street)
        assertEquals(5, state.board.size)
        assertEquals(200, state.players.sumOf { it.stack })
        assertTrue(state.winners.isNotEmpty())
    }

    @Test fun `force fold current actor selects next actor`() {
        val state = PokerEngine.startHand(
            players + TablePlayer("c", "Cam", 2, 100),
            smallBlind = 5,
            bigBlind = 10,
        )

        val folded = PokerEngine.forceFold(state, 0)

        assertTrue(folded.players.first { it.seat == 0 }.folded)
        assertEquals(1, folded.actingSeat)
        assertEquals(setOf(1, 2), folded.needsAction)
        assertEquals(HandPhase.BETTING, folded.phase)
    }

    @Test fun `force fold non-current player preserves actor and committed chips`() {
        val state = PokerEngine.startHand(
            players + TablePlayer("c", "Cam", 2, 100),
            smallBlind = 5,
            bigBlind = 10,
        )
        val committed = state.players.first { it.seat == 1 }.totalBet

        val folded = PokerEngine.forceFold(state, 1)

        val forcedPlayer = folded.players.first { it.seat == 1 }
        assertTrue(forcedPlayer.folded)
        assertEquals(committed, forcedPlayer.totalBet)
        assertEquals(0, folded.actingSeat)
        assertEquals(setOf(0, 2), folded.needsAction)
        assertEquals(folded, PokerEngine.forceFold(folded, 1))
    }

    @Test fun `force fold awards pot when one player remains`() {
        val state = PokerEngine.startHand(players, 5, 10)

        val complete = PokerEngine.forceFold(state, 0)

        assertEquals(HandPhase.COMPLETE, complete.phase)
        assertEquals(setOf("b"), complete.winners)
        assertEquals(105, complete.players.first { it.id == "b" }.stack)
        assertEquals(5, complete.players.first { it.id == "a" }.totalBet)
        assertEquals(200, complete.players.sumOf { it.stack })
    }

    @Test fun `cannot check while facing a bet`() {
        val state = PokerEngine.startHand(players, 5, 10)
        assertFailsWith<IllegalArgumentException> { PokerEngine.act(state, 0, EngineAction.Check) }
    }

    @Test fun `action amount uses the action result before automatic street advance`() {
        val initial = PokerEngine.startHand(players, 5, 10)
        assertEquals(5, actionAmountToBeforeAdvance(initial, 0, EngineAction.Fold))
        assertEquals(5, actionAmountToBeforeAdvance(initial, 0, EngineAction.Check))
        assertEquals(20, actionAmountToBeforeAdvance(initial, 0, EngineAction.RaiseTo(20)))
        assertEquals(100, actionAmountToBeforeAdvance(initial, 0, EngineAction.AllIn))

        val raised = PokerEngine.act(initial, 0, EngineAction.RaiseTo(20))
        assertEquals(20, actionAmountToBeforeAdvance(raised, 1, EngineAction.Call))
        val nextStreet = PokerEngine.act(raised, 1, EngineAction.Call)
        assertEquals(0, nextStreet.players.first { it.seat == 1 }.streetBet)
    }

    @Test fun `action amount saturates safely when stack plus street bet overflows`() {
        val state = PokerEngine.startHand(players, 5, 10).let { started ->
            started.copy(
                currentBet = Long.MAX_VALUE,
                players = started.players.map { player ->
                    if (player.seat == 0) player.copy(stack = Long.MAX_VALUE) else player
                },
            )
        }

        assertEquals(Long.MAX_VALUE, actionAmountToBeforeAdvance(state, 0, EngineAction.Call))
        assertEquals(Long.MAX_VALUE, actionAmountToBeforeAdvance(state, 0, EngineAction.AllIn))
    }
}
