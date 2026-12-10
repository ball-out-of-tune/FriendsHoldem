package com.friendholdem.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object Protocol {
    const val MAJOR = 3
    const val MINOR = 2
    const val MAX_FRAME_BYTES = 64 * 1024
    const val MAX_CHAT_BYTES = 500
    const val MAX_RECENT_TABLE_EVENTS = 100
    const val MAX_TABLE_EVENT_CARDS = 5
    const val MAX_TABLE_EVENT_AWARDS = 9
    const val MAX_PLAYERS = 9
    const val MAX_CHIPS = 1_000_000_000L
    const val MAX_SYSTEM_NOTICES = 20
    const val SERVICE_TYPE = "_lanholdem._tcp."
}

@Serializable
enum class RoomGameMode { CASUAL, KNOCKOUT }

@Serializable
data class TournamentBlindLevel(
    val smallBlind: Long,
    val bigBlind: Long,
) {
    init { require(smallBlind > 0 && bigBlind > smallBlind && bigBlind <= Protocol.MAX_CHIPS) }
}

@Serializable
data class TournamentConfig(
    val presetId: String,
    val levelDurationMillis: Long,
    val blindLevels: List<TournamentBlindLevel>,
    val rebuyDurationMillis: Long,
    val rebuyAmount: Long,
) {
    init {
        require(presetId.length in 1..64)
        require(levelDurationMillis in 60_000..24 * 60 * 60_000L)
        require(blindLevels.size in 1..12)
        require(rebuyDurationMillis >= levelDurationMillis)
        require(rebuyAmount in 100..Protocol.MAX_CHIPS)
    }
}

@Serializable
enum class TournamentStatus { NOT_STARTED, RUNNING, COMPLETED }

@Serializable
data class TournamentStanding(
    val playerId: String,
    val rank: Int? = null,
    val chips: Long,
    val eliminated: Boolean = false,
    val rebuyPending: Boolean = false,
    val placementSharePercent: Int? = null,
) {
    init {
        require(playerId.isNotBlank())
        require(rank == null || rank in 1..Protocol.MAX_PLAYERS)
        require(chips in 0..Protocol.MAX_CHIPS)
        require(placementSharePercent == null || placementSharePercent in 0..100)
    }
}

@Serializable
data class TournamentSnapshot(
    val presetId: String,
    val status: TournamentStatus,
    val rosterLocked: Boolean,
    val entrantCount: Int,
    val activeElapsedMillis: Long,
    val clockAsOfEpochMillis: Long,
    val timerRunning: Boolean,
    val currentLevelIndex: Int,
    val currentSmallBlind: Long,
    val currentBigBlind: Long,
    val nextLevelAtActiveMillis: Long? = null,
    val blindLevelPending: Boolean = false,
    val rebuyEndsAtActiveMillis: Long,
    val rebuysOpen: Boolean,
    val rebuyAmount: Long,
    val standings: List<TournamentStanding> = emptyList(),
    val championPlayerId: String? = null,
) {
    init {
        require(presetId.length in 1..64)
        require(entrantCount in 0..Protocol.MAX_PLAYERS)
        require(activeElapsedMillis >= 0 && clockAsOfEpochMillis >= 0)
        require(currentLevelIndex >= 0)
        require(currentSmallBlind > 0 && currentBigBlind > currentSmallBlind)
        require(nextLevelAtActiveMillis == null || nextLevelAtActiveMillis > activeElapsedMillis)
        require(rebuyEndsAtActiveMillis >= 0 && rebuyAmount in 100..Protocol.MAX_CHIPS)
        require(standings.size <= Protocol.MAX_PLAYERS)
    }
}

@Serializable
data class RoomConfig(
    val gameMode: RoomGameMode = RoomGameMode.CASUAL,
    val initialStack: Long = 1_000,
    val smallBlind: Long = 10,
    val bigBlind: Long = 20,
    val maxPlayers: Int = Protocol.MAX_PLAYERS,
    val rulesVersion: Int = 1,
    val tournament: TournamentConfig? = null,
) {
    init {
        require(initialStack in 100..Protocol.MAX_CHIPS) { "Invalid initial stack" }
        require(smallBlind in 1 until bigBlind) { "Invalid small blind" }
        require(bigBlind <= initialStack && bigBlind <= Protocol.MAX_CHIPS) { "Invalid big blind" }
        require(maxPlayers in 2..Protocol.MAX_PLAYERS) { "Invalid player limit" }
        require(rulesVersion > 0) { "Invalid rules version" }
    }
}

@Serializable
sealed interface WireMessage

@Serializable
enum class AuthIntent { REGISTER, PASSWORD_LOGIN, TOKEN_LOGIN }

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
    val username: String? = null,
    val password: String? = null,
    val authToken: String? = null,
    val devicePublicKey: String? = null,
    val authIntent: AuthIntent? = null,
) : WireMessage {
    init {
        require(nickname.length <= 40)
        require(installationId.length <= 128)
        require(username == null || username.length <= 64)
        require(password == null || password.length <= 128)
        require(authToken == null || authToken.length <= 256)
        require(devicePublicKey == null || devicePublicKey.length <= 512)
    }
}

@Serializable
@SerialName("create_room_request")
data class CreateRoomRequest(
    val requestId: String,
    val config: RoomConfig = RoomConfig(),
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
    val config: RoomConfig = RoomConfig(),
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
    val accountId: String? = null,
    val authToken: String? = null,
) : WireMessage

@Serializable
enum class RoomRunState { ACTIVE, PAUSE_PENDING, PAUSED }

@Serializable
enum class CommandKind {
    TAKE_SEAT, LEAVE_SEAT, SET_READY, START_GAME, PLAYER_ACTION,
    REFILL, APPROVE_REFILL, REJECT_REFILL, SEND_CHAT, RETURN_TO_SEAT, END_ROOM, KICK_PLAYER,
    PAUSE_AFTER_HAND, CANCEL_PAUSE, RESUME_ROOM, ADD_TEST_BOT, SHOW_CARDS,
}

@Serializable
data class PlayerActionPayload(
    val action: String,
    val amountTo: Long? = null,
)

@Serializable
data class RefillPayload(
    val amount: Long,
    val requestId: String? = null,
) {
    init { require(amount in 100..Protocol.MAX_CHIPS) { "Invalid refill amount" } }
}

@Serializable
enum class RefillRequestState { PENDING, APPROVED, REJECTED }

@Serializable
data class RefillRequestView(
    val requestId: String,
    val playerId: String,
    val amount: Long,
    val state: RefillRequestState = RefillRequestState.PENDING,
    val requestedAtEpochMillis: Long,
) {
    init {
        require(requestId.isNotBlank() && playerId.isNotBlank())
        require(amount in 100..Protocol.MAX_CHIPS)
    }
}

@Serializable
data class SystemNotice(
    val noticeId: String,
    val key: String,
    val playerId: String? = null,
    val amount: Long? = null,
    val resultingRevision: Long,
) {
    init {
        require(noticeId.isNotBlank() && key.length in 1..64)
        require(amount == null || amount in 0..Protocol.MAX_CHIPS)
        require(resultingRevision >= 0)
    }
}

@Serializable
@SerialName("command")
data class ClientCommand(
    val commandId: String,
    val expectedRevision: Long,
    val sessionId: String,
    val kind: CommandKind,
    val action: PlayerActionPayload? = null,
    val refill: RefillPayload? = null,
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
enum class PlayerParticipationStatus {
    PLAYING, SITTING_OUT, WAITING_NEXT_HAND, WAITING_REFILL,
    ELIMINATED, ELIMINATED_AWAITING_APPROVAL,
}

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
) {
    init {
        require(playerId.isNotBlank() && nickname.length in 1..40)
        require(seat == null || seat in 0 until Protocol.MAX_PLAYERS)
        require(chips in 0..Protocol.MAX_CHIPS && streetBet in 0..Protocol.MAX_CHIPS)
        require(cards.size <= 2)
        require(cards.filterNotNull().all { runCatching { ProtocolCardCodec.decode(it) }.isSuccess })
    }
}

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
    val roomConfig: RoomConfig = RoomConfig(),
    val refillRequests: List<RefillRequestView> = emptyList(),
    val systemNotices: List<SystemNotice> = emptyList(),
    val tournament: TournamentSnapshot? = null,
    val roomRunState: RoomRunState = RoomRunState.ACTIVE,
    val hostPlayerId: String? = null,
    val bettingOptions: BettingOptionsPayload? = null,
    val tableEventCursor: Long = 0,
    val recentTableEvents: List<TableEvent> = emptyList(),
    val nextHandAtEpochMillis: Long? = null,
    val autoNextHand: Boolean = true,
) : WireMessage {
    init {
        require(stateRevision >= 0 && tableEventCursor >= 0) { "Revisions must be non-negative" }
        require(board.size <= 5 && board.distinct().size == board.size) { "Invalid board" }
        require(board.all { runCatching { ProtocolCardCodec.decode(it) }.isSuccess }) { "Invalid board card" }
        require(pots.all { it in 0..Protocol.MAX_CHIPS }) { "Invalid pot" }
        require(players.size <= roomConfig.maxPlayers && players.map { it.playerId }.distinct().size == players.size) {
            "Invalid players"
        }
        require(players.mapNotNull { it.seat }.distinct().size == players.mapNotNull { it.seat }.size) {
            "Duplicate occupied seat"
        }
        require(refillRequests.size <= roomConfig.maxPlayers) { "Too many refill requests" }
        require(systemNotices.size <= Protocol.MAX_SYSTEM_NOTICES) { "Too many system notices" }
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
