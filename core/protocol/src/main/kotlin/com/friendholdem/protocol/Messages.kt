package com.friendholdem.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object Protocol {
    const val MAJOR = 2
    const val MINOR = 6
    const val MAX_FRAME_BYTES = 64 * 1024
    const val MAX_CHAT_BYTES = 500
    const val MAX_RECENT_TABLE_EVENTS = 100
    const val MAX_TABLE_EVENT_CARDS = 5
    const val MAX_TABLE_EVENT_AWARDS = 9
    const val SERVICE_TYPE = "_lanholdem._tcp."
}

@Serializable
sealed interface WireMessage

@Serializable
@SerialName("hello")
data class Hello(
    val protocolMajor: Int = Protocol.MAJOR,
    val protocolMinor: Int = Protocol.MINOR,
    val appVersion: String,
    val roomId: String? = null,
    val nickname: String,
    val installationId: String,
    val resumeToken: String? = null,
    val admissionToken: String? = null,
    val hostCredential: String? = null,
) : WireMessage

@Serializable
@SerialName("create_room_request")
data class CreateRoomRequest(
    val requestId: String,
) : WireMessage

@Serializable
@SerialName("create_room_response")
data class CreateRoomResponse(
    val requestId: String,
    val roomId: String,
    val inviteCode: String,
    val hostCredential: String,
    val admissionToken: String,
    val expiresAtEpochMillis: Long,
) : WireMessage

@Serializable
@SerialName("resolve_invite_request")
data class ResolveInviteRequest(
    val requestId: String,
    val inviteCode: String,
) : WireMessage

@Serializable
@SerialName("resolve_invite_response")
data class ResolveInviteResponse(
    val requestId: String,
    val roomId: String,
    val admissionToken: String,
    val expiresAtEpochMillis: Long,
) : WireMessage

@Serializable
@SerialName("directory_error")
data class DirectoryError(
    val requestId: String,
    val code: String,
) : WireMessage

@Serializable
@SerialName("welcome")
data class Welcome(
    val playerId: String,
    val sessionId: String,
    val resumeToken: String,
    val roomId: String,
    val roomEpoch: Long,
    val stateRevision: Long,
    val heartbeatMillis: Long = 5_000,
    val protocolMinor: Int = 0,
    val hostPlayerId: String? = null,
    val capabilities: List<String> = emptyList(),
) : WireMessage

@Serializable
enum class RoomRunState { ACTIVE, PAUSE_PENDING, PAUSED }

@Serializable
enum class CommandKind {
    TAKE_SEAT, LEAVE_SEAT, SET_READY, START_GAME, PLAYER_ACTION,
    REFILL, SEND_CHAT, RETURN_TO_SEAT, END_ROOM, KICK_PLAYER,
    PAUSE_AFTER_HAND, CANCEL_PAUSE, RESUME_ROOM, ADD_TEST_BOT, SHOW_CARDS,
}

@Serializable
data class PlayerActionPayload(
    val action: String,
    val amountTo: Long? = null,
)

@Serializable
@SerialName("command")
data class ClientCommand(
    val commandId: String,
    val expectedRevision: Long,
    val sessionId: String,
    val kind: CommandKind,
    val action: PlayerActionPayload? = null,
    val text: String? = null,
    val targetPlayerId: String? = null,
) : WireMessage

@Serializable
@SerialName("command_result")
data class CommandResult(
    val commandId: String,
    val accepted: Boolean,
    val resultingRevision: Long,
    val errorCode: String? = null,
) : WireMessage

@Serializable
enum class CardVisibility { HIDDEN, PRIVATE, SHOWDOWN, VOLUNTARY }

@Serializable
enum class PlayerParticipationStatus { PLAYING, SITTING_OUT, WAITING_NEXT_HAND, ELIMINATED }

@Serializable
data class PublicPlayer(
    val playerId: String,
    val nickname: String,
    val seat: Int?,
    val chips: Long,
    val streetBet: Long,
    val folded: Boolean,
    val allIn: Boolean,
    val connected: Boolean,
    val cards: List<String?> = emptyList(),
    val cardVisibility: CardVisibility = CardVisibility.HIDDEN,
    val participationStatus: PlayerParticipationStatus = PlayerParticipationStatus.PLAYING,
)

@Serializable
enum class TableEventKind {
    HAND_STARTED,
    BLIND_POSTED,
    PLAYER_ACTED,
    STREET_DEALT,
    CARDS_REVEALED,
    POT_AWARDED,
    HAND_COMPLETED,
}

/**
 * A bounded, presentation-safe projection of an authoritative table event.
 *
 * For [TableEventKind.PLAYER_ACTED], [amount] is the acting player's [PublicPlayer.streetBet]
 * after the action completes: the amount-to for the current street. This same meaning applies
 * to every action, including CHECK and FOLD.
 */
@Serializable
data class TableEvent(
    val eventId: String,
    val sequence: Long,
    val handId: Long? = null,
    val resultingRevision: Long,
    val kind: TableEventKind,
    val playerId: String? = null,
    val action: String? = null,
    val amount: Long? = null,
    val street: String? = null,
    val cards: List<String> = emptyList(),
    val potIndex: Int? = null,
    val awards: Map<String, Long> = emptyMap(),
    val revealReason: CardVisibility? = null,
) {
    init {
        require(eventId.isNotBlank()) { "Table event id must not be blank" }
        require(sequence >= 0) { "Table event sequence must be non-negative" }
        require(resultingRevision >= 0) { "Resulting revision must be non-negative" }
        require(amount == null || amount >= 0) { "Table event amount must be non-negative" }
        require(potIndex == null || potIndex >= 0) { "Pot index must be non-negative" }
        require(cards.size <= Protocol.MAX_TABLE_EVENT_CARDS) { "Too many cards in table event" }
        require(awards.size <= Protocol.MAX_TABLE_EVENT_AWARDS) { "Too many awards in table event" }
        require(awards.keys.all { it.isNotBlank() }) { "Award player ids must not be blank" }
        require(awards.values.all { it >= 0 }) { "Award amounts must be non-negative" }
    }
}

@Serializable
data class BettingOptionsPayload(
    val currentBet: Long,
    val callAmount: Long,
    val minRaiseTo: Long? = null,
    val maxRaiseTo: Long? = null,
    val allInTo: Long,
    val pot33AmountTo: Long? = null,
    val pot66AmountTo: Long? = null,
    val pot100AmountTo: Long? = null,
)

@Serializable
@SerialName("snapshot")
data class StateSnapshot(
    val roomId: String,
    val roomEpoch: Long,
    val handId: Long?,
    val stateRevision: Long,
    val phase: String,
    val dealerSeat: Int?,
    val actingPlayerId: String?,
    val actionDeadlineEpochMillis: Long?,
    val board: List<String>,
    val pots: List<Long>,
    val players: List<PublicPlayer>,
    val legalActions: List<String>,
    val roomRunState: RoomRunState = RoomRunState.ACTIVE,
    val hostPlayerId: String? = null,
    val bettingOptions: BettingOptionsPayload? = null,
    val tableEventCursor: Long = 0,
    val recentTableEvents: List<TableEvent> = emptyList(),
    val nextHandAtEpochMillis: Long? = null,
    val autoNextHand: Boolean = true,
) : WireMessage {
    init {
        require(tableEventCursor >= 0) { "Table event cursor must be non-negative" }
        require(recentTableEvents.size <= Protocol.MAX_RECENT_TABLE_EVENTS) {
            "Too many recent table events"
        }
    }
}

@Serializable
@SerialName("chat")
data class ChatMessage(
    val messageId: String,
    val playerId: String,
    val nickname: String,
    val text: String,
    val sentAtEpochMillis: Long,
) : WireMessage {
    init {
        require(text.toByteArray(Charsets.UTF_8).size <= Protocol.MAX_CHAT_BYTES) {
            "Chat message exceeds ${Protocol.MAX_CHAT_BYTES} UTF-8 bytes"
        }
        require(text.none { it.code < 0x20 && it != '\n' && it != '\t' }) {
            "Chat message contains control characters"
        }
    }
}

@Serializable
enum class ReplayScopeKind { SINGLE_HAND, WHOLE_ROOM }

@Serializable
data class ReplayScope(
    val kind: ReplayScopeKind,
    val handIds: List<String> = emptyList(),
) {
    init {
        require(handIds.size <= 500)
        require(kind != ReplayScopeKind.SINGLE_HAND || handIds.size == 1)
    }
}

@Serializable
enum class ReplayRequestStatus { PENDING, APPROVED, REJECTED, REVOKED, DOWNLOADED }

@Serializable
@SerialName("replay_access_request")
data class ReplayAccessRequest(
    val requestId: String,
    val roomId: String,
    val requesterPlayerId: String,
    val requesterKeyFingerprint: String,
    val scope: ReplayScope,
    val requestedAtEpochMillis: Long,
) : WireMessage

@Serializable
@SerialName("replay_access_decision")
data class ReplayAccessDecision(
    val requestId: String,
    val approved: Boolean,
    val decidedAtEpochMillis: Long,
    val signedGrantToken: String? = null,
    val reasonCode: String? = null,
) : WireMessage

@Serializable
@SerialName("replay_access_status")
data class ReplayAccessStatus(
    val requestId: String,
    val status: ReplayRequestStatus,
    val scope: ReplayScope,
    val signedGrantToken: String? = null,
) : WireMessage

@Serializable
@SerialName("replay_download_request")
data class ReplayDownloadRequest(
    val requestId: String,
    val signedGrantToken: String,
    val handId: String,
    val nextChunk: Int = 0,
) : WireMessage

@Serializable
@SerialName("replay_download_manifest")
data class ReplayDownloadManifest(
    val packageId: String,
    val handId: String,
    val projectionLevel: String,
    val chunkCount: Int,
    val totalBytes: Long,
    val contentSha256: String,
    val hostSignature: String,
) : WireMessage

@Serializable
@SerialName("replay_chunk")
data class ReplayChunk(
    val packageId: String,
    val index: Int,
    val bytes: ByteArray,
    val chunkSha256: String,
) : WireMessage {
    init { require(bytes.size <= 32 * 1024) }
}

@Serializable
@SerialName("replay_download_complete")
data class ReplayDownloadComplete(val packageId: String) : WireMessage

@Serializable
@SerialName("ping")
data class Ping(val nonce: Long, val stateRevision: Long) : WireMessage

@Serializable
@SerialName("pong")
data class Pong(val nonce: Long, val stateRevision: Long) : WireMessage

@Serializable
enum class RoomCloseReason { HOST_ENDED, HOST_UNAVAILABLE, PROTOCOL_ERROR }

@Serializable
@SerialName("room_closed")
data class RoomClosed(val reason: RoomCloseReason) : WireMessage

@Serializable
@SerialName("protocol_error")
data class ProtocolError(val code: String) : WireMessage
