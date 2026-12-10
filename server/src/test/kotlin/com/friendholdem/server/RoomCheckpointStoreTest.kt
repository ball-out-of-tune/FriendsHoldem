package com.friendholdem.server

import com.friendholdem.protocol.PlayerParticipationStatus
import com.friendholdem.protocol.RoomRunState
import com.friendholdem.tournament.SmallTournamentPreset
import com.friendholdem.tournament.TournamentEntrant
import com.friendholdem.tournament.TournamentState
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class RoomCheckpointStoreTest {
    @Test
    fun `atomically saves loads and forces recovered room paused`() {
        val directory = Files.createTempDirectory("room-checkpoint-test")
        val store = RoomCheckpointStore(directory)
        val checkpoint = RoomCheckpoint(
            roomId = "room-a",
            players = listOf(
                CheckpointPlayer("p1", "Alice", "install-a", 2, 875, PlayerParticipationStatus.PLAYING),
                CheckpointPlayer("p2", "Bot", "server-ai", 5, 1_125, PlayerParticipationStatus.SITTING_OUT),
            ),
            dealerSeat = 5,
            handNumber = 12,
            runState = RoomRunState.ACTIVE,
            autoNextHand = true,
            config = SmallTournamentPreset.roomConfig(),
            tournamentState = TournamentState(
                entrants = listOf(TournamentEntrant("p1", 2), TournamentEntrant("p2", 5)),
                accumulatedActiveMillis = 1_234,
            ),
        )

        store.save(checkpoint)
        val loaded = assertNotNull(store.load("room-a"))
        assertEquals(checkpoint.copy(runState = RoomRunState.PAUSED), loaded)
        assertEquals(listOf(loaded), store.loadAll())
        assertFalse(Files.list(directory).use { files -> files.anyMatch { it.fileName.toString().endsWith(".tmp") } })
    }
}
