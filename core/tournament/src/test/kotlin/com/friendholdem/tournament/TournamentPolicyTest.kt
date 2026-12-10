package com.friendholdem.tournament

import com.friendholdem.protocol.TournamentStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TournamentPolicyTest {
    private val config = SmallTournamentPreset.tournament

    @Test fun `preset supports the full nine player table`() {
        assertEquals(9, SmallTournamentPreset.roomConfig().maxPlayers)
        val state = TournamentPolicy.lockRoster(
            (0 until 9).map { "p$it" to it },
            (0 until 9).associate { "p$it" to 10_000L },
            dealerSeat = 0,
        )
        assertEquals(9, state.entrants.size)
        assertTrue(TournamentPolicy.placementShares(9).isEmpty())
    }

    @Test fun `blind levels change on exact active-time boundaries and final level remains`() {
        assertEquals(50L to 100L, TournamentPolicy.level(config, 0).let { it.smallBlind to it.bigBlind })
        assertEquals(50L to 100L, TournamentPolicy.level(config, TOURNAMENT_LEVEL_MILLIS - 1).let { it.smallBlind to it.bigBlind })
        assertEquals(100L to 200L, TournamentPolicy.level(config, TOURNAMENT_LEVEL_MILLIS).let { it.smallBlind to it.bigBlind })
        assertEquals(150L to 300L, TournamentPolicy.level(config, 30 * 60_000L).let { it.smallBlind to it.bigBlind })
        assertEquals(500L to 1_000L, TournamentPolicy.level(config, 90 * 60_000L).let { it.smallBlind to it.bigBlind })
        assertNull(TournamentPolicy.nextLevelAt(config, 90 * 60_000L))
    }

    @Test fun `rebuy is open strictly before forty five minutes`() {
        assertTrue(TournamentPolicy.rebuysOpen(config, TOURNAMENT_REBUY_MILLIS - 1))
        assertFalse(TournamentPolicy.rebuysOpen(config, TOURNAMENT_REBUY_MILLIS))
    }

    @Test fun `virtual placement shares exist only for four and five entrants`() {
        assertEquals(mapOf(1 to 70, 2 to 30), TournamentPolicy.placementShares(4))
        assertEquals(mapOf(1 to 60, 2 to 30, 3 to 10), TournamentPolicy.placementShares(5))
        assertTrue(TournamentPolicy.placementShares(3).isEmpty())
    }

    @Test fun `same-hand eliminations rank larger starting stack higher`() {
        val locked = TournamentPolicy.lockRoster(
            listOf("a" to 0, "b" to 1, "c" to 2, "d" to 3),
            mapOf("a" to 10_000, "b" to 6_000, "c" to 2_000, "d" to 10_000),
            dealerSeat = 3,
        )
        val after = TournamentPolicy.beginHand(
            locked, mapOf("a" to 10_000, "b" to 6_000, "c" to 2_000, "d" to 10_000),
            dealerSeat = 3, activeElapsedMillis = TOURNAMENT_REBUY_MILLIS, config = config,
        )
        val eliminations = TournamentPolicy.finalEliminations(
            after, mapOf("a" to 14_000, "b" to 0, "c" to 0, "d" to 4_000), 7,
        )
        assertEquals(listOf("c", "b"), eliminations.map { it.playerId })
        val completed = TournamentPolicy.maybeComplete(
            after.copy(eliminations = eliminations),
            mapOf("a" to 14_000, "b" to 0, "c" to 0, "d" to 0),
            TOURNAMENT_REBUY_MILLIS, config, hasPendingRebuy = false,
        )
        assertEquals(TournamentStatus.COMPLETED, completed.status)
        assertEquals("a", completed.championPlayerId)
        val standings = TournamentPolicy.standings(completed, mapOf("a" to 14_000), emptySet())
        assertEquals(1, standings.first { it.playerId == "a" }.rank)
        assertEquals(2, standings.first { it.playerId == "d" }.rank) // provisional until recorded elimination
        assertEquals(3, standings.first { it.playerId == "b" }.rank)
        assertEquals(4, standings.first { it.playerId == "c" }.rank)
    }

    @Test fun `tournament does not complete while rebuys remain open`() {
        val state = TournamentPolicy.lockRoster(listOf("a" to 0, "b" to 1), mapOf("a" to 10_000, "b" to 10_000), 0)
        val result = TournamentPolicy.maybeComplete(state, mapOf("a" to 20_000, "b" to 0), 20 * 60_000L, config, false)
        assertEquals(TournamentStatus.RUNNING, result.status)
    }
}
