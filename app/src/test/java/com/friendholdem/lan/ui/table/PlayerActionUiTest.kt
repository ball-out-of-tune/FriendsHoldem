package com.friendholdem.lan.ui.table

import com.friendholdem.protocol.TableEvent
import com.friendholdem.protocol.TableEventKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerActionUiTest {
    @Test fun `latest action per player is shown for current street`() {
        val events = listOf(
            event(1, TableEventKind.PLAYER_ACTED, "a", "CALL", 100),
            event(2, TableEventKind.PLAYER_ACTED, "b", "RAISE", 300),
            event(3, TableEventKind.PLAYER_ACTED, "a", "CALL", 300),
        )
        assertEquals(PlayerActionUi("CALL", 300, 3), latestPlayerActions(events, 7)["a"])
        assertEquals(PlayerActionUi("RAISE", 300, 2), latestPlayerActions(events, 7)["b"])
    }

    @Test fun `new street clears previous action labels`() {
        val events = listOf(
            event(1, TableEventKind.PLAYER_ACTED, "a", "CALL", 100),
            event(2, TableEventKind.STREET_DEALT),
            event(3, TableEventKind.PLAYER_ACTED, "b", "CHECK", 0),
        )
        val actions = latestPlayerActions(events, 7)
        assertTrue("a" !in actions)
        assertEquals(PlayerActionUi("CHECK", 0, 3), actions["b"])
    }

    @Test fun `events from another hand are ignored`() {
        val events = listOf(event(1, TableEventKind.PLAYER_ACTED, "a", "FOLD", 0, handId = 6))
        assertTrue(latestPlayerActions(events, 7).isEmpty())
    }

    private fun event(
        sequence: Long,
        kind: TableEventKind,
        playerId: String? = null,
        action: String? = null,
        amount: Long? = null,
        handId: Long = 7,
    ) = TableEvent(
        eventId = "e$sequence",
        sequence = sequence,
        handId = handId,
        resultingRevision = sequence,
        kind = kind,
        playerId = playerId,
        action = action,
        amount = amount,
    )
}
