package com.friendholdem.lan.ui.table

import com.friendholdem.protocol.StateSnapshot
import com.friendholdem.protocol.TableEvent
import com.friendholdem.protocol.TableEventKind
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes authoritative table events into a UI-only presentation timeline. */
class TableActionPlaybackCoordinator(
    private val playbackDelay: suspend (Long) -> Unit,
    private val motionEnabled: () -> Boolean = { true },
    private val collectPotDurationMillis: Long = DEFAULT_COLLECT_POT_DURATION_MILLIS,
) {
    constructor() : this(playbackDelay = { delay(it) })

    private val mutex = Mutex()
    private val fastForwardRequested = AtomicBoolean(false)
    private val _state = MutableStateFlow(TablePlaybackState())
    val state: StateFlow<TablePlaybackState> = _state.asStateFlow()

    private var initialized = false
    private var wasConnected = false
    private var roomEpoch: Long? = null
    private var localPlayerId: String? = null
    private var handId: Long? = null
    private var cursor = 0L
    private val seenEventIds = LinkedHashSet<String>()

    suspend fun update(snapshot: StateSnapshot?, localPlayerId: String?, connected: Boolean, now: Long) {
        val urgent = snapshot != null && shouldFastForward(snapshot, now)
        if (urgent || !motionEnabled()) fastForwardRequested.set(true)

        mutex.withLock {
            val firstObservation = !initialized
            val reconnected = initialized && connected && !wasConnected
            val identityChanged = initialized && snapshot != null &&
                (roomEpoch != snapshot.roomEpoch || this.localPlayerId != localPlayerId)
            val handChanged = initialized && snapshot != null && handId != null && handId != snapshot.handId
            initialized = true
            wasConnected = connected
            roomEpoch = snapshot?.roomEpoch ?: roomEpoch
            this.localPlayerId = localPlayerId

            if (snapshot == null) {
                _state.value = TablePlaybackState()
                cursor = 0
                handId = null
                seenEventIds.clear()
                fastForwardRequested.set(false)
                return
            }

            val candidates = snapshot.recentTableEvents.asSequence()
                .filter { it.sequence > cursor && it.sequence <= snapshot.tableEventCursor }
                .sortedBy(TableEvent::sequence)
                .toList()
            val hasGap = snapshot.tableEventCursor > cursor &&
                (candidates.isEmpty() || candidates.first().sequence != cursor + 1)
            val directSync = firstObservation || !connected || reconnected || identityChanged || handChanged || urgent ||
                !motionEnabled() || snapshot.tableEventCursor < cursor || hasGap

            if (directSync) {
                synchronize(snapshot)
                fastForwardRequested.set(false)
                return
            }

            for (event in candidates) {
                if (fastForwardRequested.get()) {
                    synchronize(snapshot)
                    fastForwardRequested.set(false)
                    return
                }
                if (event.eventId in seenEventIds || event.sequence <= cursor) continue
                when (event.kind) {
                    TableEventKind.PLAYER_ACTED -> playAction(event)
                    TableEventKind.STREET_DEALT -> playStreet(event, snapshot)
                    TableEventKind.POT_AWARDED -> playPotAward(event)
                    TableEventKind.HAND_COMPLETED -> completeHand(event)
                    TableEventKind.HAND_STARTED -> startHand()
                    else -> Unit
                }
                remember(event)
            }

            // Bounded event windows can contain duplicate IDs and non-playback events only.
            if (cursor < snapshot.tableEventCursor) cursor = snapshot.tableEventCursor
            handId = snapshot.handId
            val current = _state.value
            _state.value = current.copy(
                presentationBoard = if (current.presentationBoard == snapshot.board) current.presentationBoard else snapshot.board,
                streetBets = snapshot.players.associate { it.playerId to it.streetBet },
                isPlaying = false,
                collectingPot = false,
                currentAnnouncement = null,
            )
        }
    }

    private fun synchronize(snapshot: StateSnapshot) {
        cursor = snapshot.tableEventCursor
        handId = snapshot.handId
        seenEventIds.clear()
        snapshot.recentTableEvents.forEach { seenEventIds += it.eventId }
        trimSeenEvents()
        _state.value = TablePlaybackState(
            presentationBoard = snapshot.board,
            streetBets = snapshot.players.associate { it.playerId to it.streetBet },
            actions = latestPlayerActions(snapshot.recentTableEvents, snapshot.handId),
            settlement = settlementFrom(snapshot),
        )
    }

    private suspend fun playAction(event: TableEvent) {
        val playerId = event.playerId ?: return
        val action = event.action ?: return
        val previous = _state.value
        val display = PlayerActionUi(action, event.amount, event.sequence)
        val bets = previous.streetBets.toMutableMap()
        event.amount?.takeIf { action.uppercase() !in setOf("CHECK", "FOLD") }?.let { bets[playerId] = it }
        _state.value = previous.copy(
            streetBets = bets,
            actions = previous.actions + (playerId to display),
            currentAnnouncement = PlaybackAnnouncement.PlayerActed(playerId, display),
            isPlaying = true,
            collectingPot = false,
            checkCueSequence = event.sequence.takeIf { action.equals("CHECK", ignoreCase = true) },
        )
        waitOrFastForward(actionDuration(playerId, action))
    }

    private suspend fun playStreet(event: TableEvent, snapshot: StateSnapshot) {
        _state.value = _state.value.copy(
            currentAnnouncement = PlaybackAnnouncement.StreetDealt(event.street.orEmpty()),
            isPlaying = true,
            collectingPot = true,
        )
        if (!waitOrFastForward(collectPotDurationMillis)) return
        val board = boardAfterStreet(_state.value.presentationBoard, event, snapshot.board)
        _state.value = _state.value.copy(
            presentationBoard = board,
            streetBets = _state.value.streetBets.mapValues { 0L },
            actions = emptyMap(),
            collectingPot = false,
        )
        waitOrFastForward(maxOf(DEFAULT_ACTION_DURATION_MILLIS, event.cards.size * CARD_FLIP_INTERVAL_MILLIS))
    }

    private suspend fun playPotAward(event: TableEvent) {
        val previous = _state.value
        val combined = previous.settlement?.awards.orEmpty().toMutableMap()
        event.awards.forEach { (id, amount) -> combined[id] = (combined[id] ?: 0L) + amount }
        _state.value = previous.copy(
            settlement = SettlementUi(event.handId, combined, complete = false),
            currentAnnouncement = PlaybackAnnouncement.PotAwarded(event.potIndex, event.awards),
            isPlaying = true,
            collectingPot = true,
        )
        waitOrFastForward(collectPotDurationMillis)
    }

    private fun completeHand(event: TableEvent) {
        val previous = _state.value
        val awards = previous.settlement?.awards.orEmpty()
        _state.value = previous.copy(
            settlement = SettlementUi(event.handId, awards, complete = true),
            currentAnnouncement = PlaybackAnnouncement.HandCompleted,
            isPlaying = false,
            collectingPot = false,
        )
    }

    private fun startHand() {
        _state.value = TablePlaybackState(
            presentationBoard = emptyList(),
            streetBets = _state.value.streetBets.mapValues { 0L },
        )
    }

    private fun settlementFrom(snapshot: StateSnapshot): SettlementUi? {
        val handEvents = snapshot.recentTableEvents.filter { it.handId == snapshot.handId }
        val awards = buildMap {
            handEvents.filter { it.kind == TableEventKind.POT_AWARDED }.forEach { event ->
                event.awards.forEach { (id, amount) -> put(id, (get(id) ?: 0L) + amount) }
            }
        }
        val complete = snapshot.phase.equals("COMPLETE", true) ||
            handEvents.any { it.kind == TableEventKind.HAND_COMPLETED }
        return if (awards.isNotEmpty() || complete) SettlementUi(snapshot.handId, awards, complete) else null
    }

    private fun boardAfterStreet(oldBoard: List<String>, event: TableEvent, authoritativeBoard: List<String>): List<String> {
        if (event.cards.isNotEmpty()) return (oldBoard + event.cards).take(authoritativeBoard.size)
        val targetSize = when (event.street?.uppercase()) {
            "FLOP" -> 3
            "TURN" -> 4
            "RIVER" -> 5
            else -> authoritativeBoard.size
        }
        return authoritativeBoard.take(targetSize)
    }

    private suspend fun waitOrFastForward(durationMillis: Long): Boolean {
        var remaining = durationMillis
        while (remaining > 0 && !fastForwardRequested.get()) {
            val slice = minOf(remaining, DELAY_SLICE_MILLIS)
            playbackDelay(slice)
            remaining -= slice
        }
        return !fastForwardRequested.get()
    }

    private fun remember(event: TableEvent) {
        cursor = event.sequence
        seenEventIds += event.eventId
        trimSeenEvents()
    }

    private fun trimSeenEvents() {
        while (seenEventIds.size > MAX_SEEN_EVENT_IDS) seenEventIds.remove(seenEventIds.first())
    }

    private fun shouldFastForward(snapshot: StateSnapshot, now: Long): Boolean {
        val deadline = snapshot.actionDeadlineEpochMillis ?: return false
        return deadline - now < FAST_FORWARD_DEADLINE_MILLIS
    }

    companion object {
        const val DEFAULT_ACTION_DURATION_MILLIS = 900L
        const val BOT_ACTION_DURATION_MILLIS = 2_500L
        const val DEFAULT_COLLECT_POT_DURATION_MILLIS = 450L
        const val FAST_FORWARD_DEADLINE_MILLIS = 15_000L
        private const val CARD_FLIP_INTERVAL_MILLIS = 315L
        private const val DELAY_SLICE_MILLIS = 25L
        private const val MAX_SEEN_EVENT_IDS = 256

        fun actionDuration(playerId: String, action: String): Long {
            if (playerId.startsWith("bot-")) return BOT_ACTION_DURATION_MILLIS
            return when (action.uppercase()) {
                "CALL" -> 700L
                "BET", "RAISE", "ALL_IN", "ALLIN" -> 1_000L
                else -> 900L // CHECK, FOLD, and unknown forward-compatible actions.
            }
        }
    }
}

data class SettlementUi(
    val handId: Long?,
    val awards: Map<String, Long>,
    val complete: Boolean,
)

data class TablePlaybackState(
    val presentationBoard: List<String> = emptyList(),
    val streetBets: Map<String, Long> = emptyMap(),
    val actions: Map<String, PlayerActionUi> = emptyMap(),
    val currentAnnouncement: PlaybackAnnouncement? = null,
    val isPlaying: Boolean = false,
    val collectingPot: Boolean = false,
    val settlement: SettlementUi? = null,
    /** Non-null only for a CHECK consumed through real-time playback; direct synchronization never emits it. */
    val checkCueSequence: Long? = null,
)

sealed interface PlaybackAnnouncement {
    data class PlayerActed(val playerId: String, val action: PlayerActionUi) : PlaybackAnnouncement
    data class StreetDealt(val street: String) : PlaybackAnnouncement
    data class PotAwarded(val potIndex: Int?, val awards: Map<String, Long>) : PlaybackAnnouncement
    data object HandCompleted : PlaybackAnnouncement
}
