package com.friendholdem.lan.ui.table

import com.friendholdem.protocol.PublicPlayer
import com.friendholdem.protocol.StateSnapshot
import com.friendholdem.protocol.TableEvent
import com.friendholdem.protocol.TableEventKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TableActionPlaybackCoordinatorTest {
    @Test fun `human then multiple AI actions and street play serially`() = runBlocking {
        var elapsed = 0L
        val observed = mutableListOf<TablePlaybackState>()
        lateinit var coordinator: TableActionPlaybackCoordinator
        coordinator = TableActionPlaybackCoordinator(playbackDelay = {
            elapsed += it
            observed += coordinator.state.value
        })
        coordinator.update(snapshot(cursor = 0), "human", true, 0)

        val events = listOf(
            event(1, TableEventKind.PLAYER_ACTED, "human", "CALL", 20, street = "PREFLOP"),
            event(2, TableEventKind.PLAYER_ACTED, "bot-1", "RAISE", 60, street = "PREFLOP"),
            event(3, TableEventKind.PLAYER_ACTED, "bot-2", "CALL", 60, street = "PREFLOP"),
            event(4, TableEventKind.STREET_DEALT, cards = listOf("Ah", "Kd", "2c"), street = "FLOP"),
        )
        coordinator.update(snapshot(cursor = 4, events = events, board = listOf("Ah", "Kd", "2c")), "human", true, 0)

        assertTrue(observed.any { (it.currentAnnouncement as? PlaybackAnnouncement.PlayerActed)?.playerId == "human" })
        assertTrue(observed.any { (it.currentAnnouncement as? PlaybackAnnouncement.PlayerActed)?.playerId == "bot-1" })
        assertTrue(observed.any { (it.currentAnnouncement as? PlaybackAnnouncement.PlayerActed)?.playerId == "bot-2" })
        assertTrue(observed.any { it.collectingPot })
        assertEquals(7_095L, elapsed)
        assertEquals(listOf("Ah", "Kd", "2c"), coordinator.state.value.presentationBoard)
        assertTrue(coordinator.state.value.actions.isEmpty())
        assertFalse(coordinator.state.value.isPlaying)
    }

    @Test fun `first frame synchronizes without replay`() = runBlocking {
        var delayCalls = 0
        val coordinator = TableActionPlaybackCoordinator(playbackDelay = { delayCalls++ })
        val events = listOf(event(1, TableEventKind.PLAYER_ACTED, "bot-1", "CHECK"))

        coordinator.update(snapshot(cursor = 1, events = events, board = listOf("Ah")), "human", true, 0)

        assertEquals(0, delayCalls)
        assertEquals(listOf("Ah"), coordinator.state.value.presentationBoard)
        assertEquals("CHECK", coordinator.state.value.actions["bot-1"]?.action)
        assertEquals(null, coordinator.state.value.checkCueSequence)
    }

    @Test fun `sequence and event id duplicates do not replay`() = runBlocking {
        var elapsed = 0L
        val coordinator = TableActionPlaybackCoordinator(playbackDelay = { elapsed += it })
        coordinator.update(snapshot(cursor = 0), "human", true, 0)
        val first = event(1, TableEventKind.PLAYER_ACTED, "bot-1", "CHECK", eventId = "same")
        coordinator.update(snapshot(cursor = 1, events = listOf(first)), "human", true, 0)
        assertEquals(2_500L, elapsed)

        val duplicateId = event(2, TableEventKind.PLAYER_ACTED, "bot-1", "RAISE", 100, eventId = "same")
        coordinator.update(snapshot(cursor = 2, events = listOf(first, duplicateId)), "human", true, 0)
        coordinator.update(snapshot(cursor = 2, events = listOf(first, duplicateId)), "human", true, 0)

        assertEquals(2_500L, elapsed)
    }

    @Test fun `missing sequence gap synchronizes instead of replaying stale tail`() = runBlocking {
        var delayCalls = 0
        val coordinator = TableActionPlaybackCoordinator(playbackDelay = { delayCalls++ })
        coordinator.update(snapshot(cursor = 0), "human", true, 0)
        val tail = event(2, TableEventKind.PLAYER_ACTED, "bot-1", "CALL", 20)

        coordinator.update(snapshot(cursor = 2, events = listOf(tail), bets = mapOf("bot-1" to 20)), "human", true, 0)

        assertEquals(0, delayCalls)
        assertEquals(20L, coordinator.state.value.streetBets["bot-1"])
        assertFalse(coordinator.state.value.isPlaying)
    }

    @Test fun `local turn keeps readable playback unless deadline is short`() = runBlocking {
        var normalDelayCalls = 0
        val normal = TableActionPlaybackCoordinator(playbackDelay = { normalDelayCalls++ })
        normal.update(snapshot(cursor = 0), "human", true, 0)
        val action = event(1, TableEventKind.PLAYER_ACTED, "bot-1", "CHECK")

        normal.update(
            snapshot(cursor = 1, events = listOf(action), acting = "human", deadline = 20_000),
            "human", true, 0,
        )
        assertTrue(normalDelayCalls > 0)
        assertEquals(1L, normal.state.value.checkCueSequence)

        var urgentDelayCalls = 0
        val urgent = TableActionPlaybackCoordinator(playbackDelay = { urgentDelayCalls++ })
        urgent.update(snapshot(cursor = 0), "human", true, 0)
        urgent.update(
            snapshot(cursor = 1, events = listOf(action), acting = "human", deadline = 14_999),
            "human", true, 0,
        )
        assertEquals(0, urgentDelayCalls)
        assertFalse(urgent.state.value.isPlaying)
    }

    @Test fun `reconnect synchronizes current cursor without replay`() = runBlocking {
        var delayCalls = 0
        val coordinator = TableActionPlaybackCoordinator(playbackDelay = { delayCalls++ })
        coordinator.update(snapshot(cursor = 0), "human", false, 0)
        val action = event(1, TableEventKind.PLAYER_ACTED, "bot-1", "CHECK")
        coordinator.update(snapshot(cursor = 1, events = listOf(action)), "human", true, 0)
        assertEquals(0, delayCalls)
    }

    @Test fun `bot actions use two and a half seconds while human action durations stay unchanged`() {
        assertEquals(2_500L, TableActionPlaybackCoordinator.actionDuration("bot-1", "CHECK"))
        assertEquals(2_500L, TableActionPlaybackCoordinator.actionDuration("bot-1", "RAISE"))
        assertEquals(900L, TableActionPlaybackCoordinator.actionDuration("human", "CHECK"))
        assertEquals(900L, TableActionPlaybackCoordinator.actionDuration("human", "FOLD"))
        assertEquals(700L, TableActionPlaybackCoordinator.actionDuration("human", "CALL"))
        assertEquals(1_000L, TableActionPlaybackCoordinator.actionDuration("human", "BET"))
        assertEquals(1_000L, TableActionPlaybackCoordinator.actionDuration("human", "RAISE"))
        assertEquals(1_000L, TableActionPlaybackCoordinator.actionDuration("human", "ALL_IN"))
        assertEquals(450L, TableActionPlaybackCoordinator.DEFAULT_COLLECT_POT_DURATION_MILLIS)
    }

    @Test fun `pot award and hand completion produce settlement`() = runBlocking {
        var elapsed = 0L
        val coordinator = TableActionPlaybackCoordinator(playbackDelay = { elapsed += it })
        coordinator.update(snapshot(cursor = 0), "human", true, 0)
        val award = event(1, TableEventKind.POT_AWARDED, awards = mapOf("human" to 140), potIndex = 0)
        val complete = event(2, TableEventKind.HAND_COMPLETED)

        coordinator.update(snapshot(cursor = 2, events = listOf(award, complete), phase = "COMPLETE"), "human", true, 0)

        assertEquals(450L, elapsed)
        assertEquals(mapOf("human" to 140L), coordinator.state.value.settlement?.awards)
        assertTrue(coordinator.state.value.settlement?.complete == true)
    }

    @Test fun `hand id change forcibly replaces stale board even without playable event window`() = runBlocking {
        val coordinator = TableActionPlaybackCoordinator(playbackDelay = {})
        coordinator.update(snapshot(cursor = 5, board = listOf("AS", "KD", "2C", "3H", "4S"), handId = 7), "human", true, 0)
        coordinator.update(snapshot(cursor = 0, board = emptyList(), events = emptyList(), handId = 8), "human", true, 0)
        assertTrue(coordinator.state.value.presentationBoard.isEmpty())
        assertTrue(coordinator.state.value.actions.isEmpty())
    }

    @Test fun `new hand clears board bets actions and settlement`() = runBlocking {
        val coordinator = TableActionPlaybackCoordinator(playbackDelay = {})
        coordinator.update(snapshot(cursor = 0), "human", true, 0)
        val award = event(1, TableEventKind.POT_AWARDED, awards = mapOf("human" to 100))
        val started = event(2, TableEventKind.HAND_STARTED)
        coordinator.update(snapshot(cursor = 1, events = listOf(award), phase = "COMPLETE"), "human", true, 0)
        coordinator.update(snapshot(cursor = 2, events = listOf(award, started), board = emptyList()), "human", true, 0)

        val state = coordinator.state.value
        assertTrue(state.presentationBoard.isEmpty())
        assertTrue(state.actions.isEmpty())
        assertTrue(state.streetBets.values.all { it == 0L })
        assertEquals(null, state.settlement)
    }

    private fun snapshot(
        cursor: Long,
        events: List<TableEvent> = emptyList(),
        board: List<String> = emptyList(),
        bets: Map<String, Long> = emptyMap(),
        acting: String? = null,
        deadline: Long? = null,
        phase: String = "BETTING",
        handId: Long = 7,
    ) = StateSnapshot(
        roomId = "room",
        roomEpoch = 1,
        handId = handId,
        stateRevision = cursor,
        phase = phase,
        dealerSeat = 0,
        actingPlayerId = acting,
        actionDeadlineEpochMillis = deadline,
        board = board,
        pots = listOf(100),
        players = listOf(
            player("human", 0, bets["human"] ?: 0),
            player("bot-1", 1, bets["bot-1"] ?: 0),
            player("bot-2", 2, bets["bot-2"] ?: 0),
        ),
        legalActions = emptyList(),
        tableEventCursor = cursor,
        recentTableEvents = events,
    )

    private fun player(id: String, seat: Int, bet: Long) = PublicPlayer(
        playerId = id,
        nickname = id,
        seat = seat,
        chips = 1_000,
        streetBet = bet,
        folded = false,
        allIn = false,
        connected = true,
    )

    private fun event(
        sequence: Long,
        kind: TableEventKind,
        playerId: String? = null,
        action: String? = null,
        amount: Long? = null,
        cards: List<String> = emptyList(),
        street: String? = null,
        eventId: String = "e$sequence",
        awards: Map<String, Long> = emptyMap(),
        potIndex: Int? = null,
    ) = TableEvent(
        eventId = eventId,
        sequence = sequence,
        handId = 7,
        resultingRevision = sequence,
        kind = kind,
        playerId = playerId,
        action = action,
        amount = amount,
        cards = cards,
        street = street,
        awards = awards,
        potIndex = potIndex,
    )
}
