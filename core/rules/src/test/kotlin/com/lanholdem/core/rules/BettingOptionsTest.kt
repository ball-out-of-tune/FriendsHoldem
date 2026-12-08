package com.lanholdem.core.rules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class BettingOptionsTest {
    @Test fun `calculates full raise range and quick pot targets`() {
        val state = PokerEngine.startHand(players(100, 100), 5, 10)

        assertEquals(
            BettingOptions(currentBet = 10, toCall = 5, minRaiseTo = 20, maxRaiseTo = 100, allInTo = 100),
            BettingOptionsCalculator.calculate(state, 0),
        )
        assertEquals(20, BettingOptionsCalculator.pot33AmountTo(state, 0))
        assertEquals(20, BettingOptionsCalculator.pot66AmountTo(state, 0))
        assertEquals(25, BettingOptionsCalculator.pot100AmountTo(state, 0))
    }

    @Test fun `short stack has call amount but no full raise range`() {
        val state = PokerEngine.startHand(players(12, 100), 5, 10)
        val options = BettingOptionsCalculator.calculate(state, 0)

        assertEquals(5, options.toCall)
        assertEquals(12, options.allInTo)
        assertNull(options.minRaiseTo)
        assertNull(options.maxRaiseTo)
        assertNull(BettingOptionsCalculator.pot100AmountTo(state, 0))
        assertEquals(setOf("FOLD", "CALL", "ALL_IN"), PokerEngine.legalActions(state))
    }

    @Test fun `stack shorter than call reports only chips actually callable`() {
        val state = PokerEngine.startHand(players(7, 100), 5, 10)
        assertEquals(2, BettingOptionsCalculator.calculate(state, 0).toCall)
        assertEquals(setOf("FOLD", "CALL", "ALL_IN"), PokerEngine.legalActions(state))
    }

    @Test fun `raise blocked seat has no full range or quick targets`() {
        val state = PokerEngine.startHand(players(100, 100), 5, 10).copy(raiseBlocked = setOf(0))
        val options = BettingOptionsCalculator.calculate(state, 0)

        assertNull(options.minRaiseTo)
        assertNull(options.maxRaiseTo)
        assertNull(BettingOptionsCalculator.pot33AmountTo(state, 0))
        assertEquals(setOf("FOLD", "CALL", "ALL_IN"), PokerEngine.legalActions(state))
        assertFailsWith<IllegalArgumentException> { PokerEngine.act(state, 0, EngineAction.RaiseTo(20)) }
    }

    @Test fun `quick increments use half up rounding and no current bet offset`() {
        val original = PokerEngine.startHand(players(100, 100), 5, 10)
        val state = original.copy(
            players = original.players.map { it.copy(streetBet = 0, totalBet = 25) },
            currentBet = 0,
            lastFullRaise = 1,
        )

        assertEquals(17, BettingOptionsCalculator.pot33AmountTo(state, 0))
        assertEquals(33, BettingOptionsCalculator.pot66AmountTo(state, 0))
        assertEquals(50, BettingOptionsCalculator.pot100AmountTo(state, 0))
    }

    @Test fun `quick target saturates arithmetic and clamps to legal maximum`() {
        val original = PokerEngine.startHand(players(Long.MAX_VALUE, Long.MAX_VALUE), 1, 2)
        val state = original.copy(
            players = original.players.map { it.copy(totalBet = Long.MAX_VALUE) },
            currentBet = 2,
            lastFullRaise = 2,
        )

        assertEquals(Long.MAX_VALUE, state.pot)
        assertEquals(Long.MAX_VALUE, BettingOptionsCalculator.pot100AmountTo(state, 0))
    }

    @Test fun `timeout checks when possible and folds otherwise`() {
        val facingBet = PokerEngine.startHand(players(100, 100), 5, 10)
        assertEquals(EngineAction.Fold, TimeoutPolicy.choose(facingBet))

        val canCheck = facingBet.copy(
            players = facingBet.players.map { if (it.seat == 0) it.copy(streetBet = 10, totalBet = 10) else it },
        )
        assertEquals(EngineAction.Check, TimeoutPolicy.choose(canCheck))
    }

    private fun players(firstStack: Long, secondStack: Long) = listOf(
        TablePlayer("a", "Ada", 0, firstStack),
        TablePlayer("b", "Ben", 1, secondStack),
    )
}
