package com.friendholdem.lan.ui.table

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TableUiStateHelpersTest {
    @Test fun `action bar is rendered only for participating local actor`() {
        assertTrue(shouldRenderActionBar("BETTING", "me", "me", null))
        assertTrue(shouldRenderActionBar("BETTING", "me", "me", "ACTIVE"))
        assertFalse(shouldRenderActionBar("BETTING", "other", "me", "ACTIVE"))
        assertFalse(shouldRenderActionBar("COMPLETE", "me", "me", "ACTIVE"))
        assertFalse(shouldRenderActionBar("BETTING", "me", "me", "WAITING_NEXT_HAND"))
        assertFalse(shouldRenderActionBar("BETTING", "me", "me", "SITTING_OUT"))
        assertFalse(shouldRenderActionBar("BETTING", "me", "me", "ELIMINATED"))
    }

    @Test fun `seat status has deterministic visible priority`() {
        val ready = TableSeatUi("1", "Neo", 1, 1_000)
        assertEquals(SeatStatus.Ready, seatStatus(ready))
        assertEquals(SeatStatus.Offline, seatStatus(ready.copy(connected = false)))
        assertEquals(SeatStatus.SittingOut, seatStatus(ready.copy(participation = "SITTING_OUT")))
        assertEquals(SeatStatus.AllIn, seatStatus(ready.copy(allIn = true, connected = false)))
        assertEquals(SeatStatus.Folded, seatStatus(ready.copy(folded = true, allIn = true)))
    }

    @Test fun `future protocol getters are read when available and absent getters are safe`() {
        val future = FutureProtocolShape()
        assertEquals("WAITING_NEXT_HAND", future.forwardCompatibleString("getParticipation"))
        assertEquals(12_345L, future.forwardCompatibleLong("getNextHandAt"))
        assertNull(future.forwardCompatibleString("getUnknownField"))
    }

    private class FutureProtocolShape {
        fun getParticipation() = "WAITING_NEXT_HAND"
        fun getNextHandAt() = 12_345L
    }
}
