package com.lanholdem.core.rules

import com.lanholdem.core.model.GameState
import com.lanholdem.core.model.PlayerState
import com.lanholdem.core.model.Street
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class TableAndActionsTest {
    @Test fun `heads-up dealer posts small blind and acts first preflop`() {
        assertEquals(BlindSeats(2, 7), TableOrder.blindSeats(listOf(2, 7), dealerSeat = 2))
        assertEquals(listOf(2, 7), TableOrder.preFlopActionOrder(listOf(2, 7), dealerSeat = 2))
        assertEquals(listOf(7, 2), TableOrder.postFlopActionOrder(listOf(2, 7), dealerSeat = 2))
    }

    @Test fun `multiway action starts left of big blind then left of dealer`() {
        val seats = listOf(0, 3, 6, 8)
        assertEquals(BlindSeats(6, 8), TableOrder.blindSeats(seats, dealerSeat = 3))
        assertEquals(listOf(0, 3, 6, 8), TableOrder.preFlopActionOrder(seats, dealerSeat = 3))
        assertEquals(listOf(6, 8, 0, 3), TableOrder.postFlopActionOrder(seats, dealerSeat = 3))
        assertEquals(6, TableOrder.nextDealerSeat(seats, 3))
    }

    @Test fun `legal actions include call and full raises`() {
        val state = state(
            players = listOf(player("a", 0, 1_000, committed = 20), player("b", 1, 900, committed = 100)),
            currentBet = 100,
            minRaise = 80,
            acting = 0,
        )
        val legal = LegalActions.calculate(state)
        assertTrue(legal.canFold)
        assertFalse(legal.canCheck)
        assertEquals(80L, legal.callAmount)
        assertEquals(AmountRange(180, 1_020), legal.raiseTo)
        assertEquals(1_020L, legal.allInTo)
        assertNull(legal.betTo)
    }

    @Test fun `big blind option allows checking or raising`() {
        val state = state(
            players = listOf(player("small", 0, 980, committed = 20), player("big", 1, 960, committed = 40)),
            currentBet = 40,
            minRaise = 40,
            acting = 1,
        )
        val legal = LegalActions.calculate(state)
        assertTrue(legal.canCheck)
        assertNull(legal.callAmount)
        assertEquals(AmountRange(80, 1_000), legal.raiseTo)
        assertNull(legal.betTo)
    }

    @Test fun `short stack can call all-in but cannot make an undersized raise`() {
        val state = state(
            players = listOf(player("a", 0, 60, committed = 20), player("b", 1, 900, committed = 100)),
            currentBet = 100,
            minRaise = 80,
            acting = 0,
        )
        val legal = LegalActions.calculate(state)
        assertEquals(60L, legal.callAmount)
        assertEquals(80L, legal.allInTo)
        assertNull(legal.raiseTo)
    }

    @Test fun `unopened pot allows check bet and all-in`() {
        val state = state(
            players = listOf(player("a", 0, 100), player("b", 1, 100)),
            currentBet = 0,
            minRaise = 20,
            acting = 0,
            street = Street.FLOP,
        )
        val legal = LegalActions.calculate(state)
        assertTrue(legal.canCheck)
        assertEquals(AmountRange(20, 100), legal.betTo)
        assertEquals(100L, legal.allInTo)
        assertNull(legal.callAmount)
    }

    @Test fun `non-acting folded and all-in players have no actions`() {
        val base = state(listOf(player("a", 0, 100), player("b", 1, 100)), 0, 20, acting = 0)
        assertEquals(LegalActions(), LegalActions.calculate(base, 1))
        val allIn = state(listOf(player("a", 0, 0, allIn = true), player("b", 1, 100)), 0, 20, acting = 0)
        assertEquals(LegalActions(), LegalActions.calculate(allIn))
    }

    @Test fun `chip models reject negative values`() {
        assertFailsWith<IllegalArgumentException> { player("a", 0, -1) }
        assertFailsWith<IllegalArgumentException> {
            state(listOf(player("a", 0, 100), player("b", 1, 100)), -1, 20, 0)
        }
    }

    private fun player(id: String, seat: Int, stack: Long, committed: Long = 0, allIn: Boolean = false) =
        PlayerState(id, seat, stack, committed, committed, allIn = allIn)

    private fun state(
        players: List<PlayerState>,
        currentBet: Long,
        minRaise: Long,
        acting: Int?,
        street: Street = Street.PRE_FLOP,
    ) = GameState(players, dealerSeat = players.first().seat, street = street, currentBet = currentBet,
        minimumRaise = minRaise, actingSeat = acting)
}
