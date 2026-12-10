package com.friendholdem.lan

import com.friendholdem.lan.network.turnDeadlineEpochMillis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BettingUiHelpersTest {
    @Test fun countdownRoundsUpAndStopsAtZero() {
        assertEquals(20, countdownSeconds(24_000, 0))
        assertEquals(20, countdownSeconds(20_000, 1))
        assertEquals(1, countdownSeconds(20_000, 19_999))
        assertEquals(0, countdownSeconds(20_000, 20_001))
        assertNull(countdownSeconds(null, 0))
    }

    @Test fun lanTurnDeadlineAddsPlaybackDelayOnlyAfterBotAction() {
        assertEquals(122_500L, turnDeadlineEpochMillis(100_000L, botActed = true))
        assertEquals(120_000L, turnDeadlineEpochMillis(100_000L, botActed = false))
    }

    @Test fun tournamentClockIsUnboundedAndFormatsMinutes() {
        assertEquals(905_000L, tournamentElapsedMillis(900_000, 10_000, true, 15_000))
        assertEquals(900_000L, tournamentElapsedMillis(900_000, 10_000, false, 15_000))
        assertEquals("15:00", formatTournamentDuration(900_000))
        assertEquals("00:01", formatTournamentDuration(1))
        assertEquals("00:00", formatTournamentDuration(-1))
    }

    @Test fun raiseAmountMustBeNumericAndInRange() {
        assertEquals(300L, validRaiseAmount("300", 200, 500))
        assertNull(validRaiseAmount("199", 200, 500))
        assertNull(validRaiseAmount("501", 200, 500))
        assertNull(validRaiseAmount("3x", 200, 500))
        assertNull(validRaiseAmount("300", null, 500))
    }
}
