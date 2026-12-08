package com.lanholdem.core.rules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TestBotPolicyTest {
    @Test fun `bot chooses only legal action when acting`() {
        val state = PokerEngine.startHand(
            listOf(TablePlayer("human", "Human", 0, 1_000), TablePlayer("bot", "AI", 1, 1_000)),
            smallBlind = 5,
            bigBlind = 10,
        )
        assertNull(TestBotPolicy.choose(state, "bot"))
        val afterCall = PokerEngine.act(state, 0, EngineAction.Call)
        assertEquals(EngineAction.Check, TestBotPolicy.choose(afterCall, "bot"))
    }

    @Test fun `bot folds when call exceeds conservative threshold`() {
        var state = PokerEngine.startHand(
            listOf(TablePlayer("bot", "AI", 0, 100), TablePlayer("human", "Human", 1, 1_000)),
            smallBlind = 5,
            bigBlind = 10,
        )
        state = PokerEngine.act(state, 0, EngineAction.RaiseTo(40))
        val afterRaise = PokerEngine.act(state, 1, EngineAction.RaiseTo(100))
        assertEquals(EngineAction.Fold, TestBotPolicy.choose(afterRaise, "bot"))
    }
}
