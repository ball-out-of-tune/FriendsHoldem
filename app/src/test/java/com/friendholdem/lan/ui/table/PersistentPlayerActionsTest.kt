package com.friendholdem.lan.ui.table

import com.friendholdem.protocol.TableEvent
import com.friendholdem.protocol.TableEventKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PersistentPlayerActionsTest {
    @Test fun `action remains through later snapshots until street is dealt`() {
        val check = event(1, TableEventKind.PLAYER_ACTED, "bot", "CHECK")
        assertEquals("CHECK", latestPlayerActions(listOf(check), 11)["bot"]?.action)
        // A heartbeat/new snapshot with the same event still preserves the action.
        assertEquals("CHECK", latestPlayerActions(listOf(check), 11)["bot"]?.action)
    }

    @Test fun `street dealt clears previous street actions`() {
        val events = listOf(
            event(1, TableEventKind.PLAYER_ACTED, "bot", "CHECK"),
            event(2, TableEventKind.STREET_DEALT),
        )
        assertFalse("bot" in latestPlayerActions(events, 11))
    }

    private fun event(sequence: Long, kind: TableEventKind, playerId: String? = null, action: String? = null) =
        TableEvent(
            eventId = "e$sequence",
            sequence = sequence,
            handId = 11,
            resultingRevision = sequence,
            kind = kind,
            playerId = playerId,
            action = action,
        )
}
