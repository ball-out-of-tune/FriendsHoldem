package com.lanholdem.core.history

import com.lanholdem.core.model.Card
import com.lanholdem.core.model.Street
import kotlinx.serialization.Serializable

/** The stable event names stored in an envelope. */
@Serializable
enum class HandEventType {
    HAND_STARTED,
    HOLE_CARDS_DEALT,
    BLIND_POSTED,
    PLAYER_ACTED,
    STREET_DEALT,
    POT_AWARDED,
    HAND_COMPLETED,
}

@Serializable
data class HistoryPlayer(
    val playerId: String,
    val nickname: String,
    val seat: Int,
    val startingStack: Long,
)

@Serializable
sealed interface HandEventPayload {
    val type: HandEventType
}

@Serializable
data class HandStarted(
    val players: List<HistoryPlayer>,
    val dealerSeat: Int,
    val smallBlind: Long,
    val bigBlind: Long,
) : HandEventPayload {
    override val type = HandEventType.HAND_STARTED
}

@Serializable
data class HoleCardsDealt(
    val playerId: String,
    val cards: List<Card>,
) : HandEventPayload {
    init { require(cards.size == 2) { "Exactly two hole cards are required" } }
    override val type = HandEventType.HOLE_CARDS_DEALT
}

@Serializable
enum class BlindKind { SMALL, BIG }

@Serializable
data class BlindPosted(
    val playerId: String,
    val kind: BlindKind,
    val amount: Long,
) : HandEventPayload {
    init { require(amount >= 0) }
    override val type = HandEventType.BLIND_POSTED
}

@Serializable
enum class HistoryAction { FOLD, CHECK, CALL, BET, RAISE, ALL_IN }

@Serializable
data class PlayerActed(
    val playerId: String,
    val action: HistoryAction,
    /** Chips added by this action, not the resulting bet-to amount. */
    val amount: Long = 0,
) : HandEventPayload {
    init { require(amount >= 0) }
    override val type = HandEventType.PLAYER_ACTED
}

@Serializable
data class StreetDealt(
    val street: Street,
    val cards: List<Card>,
) : HandEventPayload {
    init {
        require(street == Street.FLOP || street == Street.TURN || street == Street.RIVER)
        require(cards.size == if (street == Street.FLOP) 3 else 1)
    }
    override val type = HandEventType.STREET_DEALT
}

@Serializable
data class PotAwarded(
    /** Player id to chips awarded. Iteration order has no effect on canonical bytes. */
    val awards: Map<String, Long>,
    /** Cards intentionally exposed at showdown. Omit mucked hands. */
    val revealedHoleCards: Map<String, List<Card>> = emptyMap(),
) : HandEventPayload {
    init {
        require(awards.isNotEmpty())
        require(awards.values.all { it >= 0 })
        require(revealedHoleCards.values.all { it.size == 2 })
    }
    override val type = HandEventType.POT_AWARDED
}

@Serializable
data class HandCompleted(
    val finalStacks: Map<String, Long>,
    val winnerIds: Set<String>,
) : HandEventPayload {
    init { require(finalStacks.values.all { it >= 0 }) }
    override val type = HandEventType.HAND_COMPLETED
}

@Serializable
data class HandEventEnvelope(
    val schemaVersion: Int,
    val roomId: String,
    val epoch: Long,
    val handId: String,
    val sequence: Long,
    val eventId: String,
    val time: Long,
    val actor: String?,
    val type: HandEventType,
    val payload: HandEventPayload,
    val previousHash: String,
    val eventHash: String,
) {
    init {
        require(schemaVersion > 0)
        require(roomId.isNotBlank() && handId.isNotBlank() && eventId.isNotBlank())
        require(epoch >= 0 && sequence >= 0 && time >= 0)
        require(type == payload.type) { "Envelope type does not match payload" }
    }
}

@Serializable
enum class ReplayVisibility { PUBLIC, SELF, FULL }

@Serializable
data class ReplayPackageManifest(
    val schemaVersion: Int,
    val roomId: String,
    val epoch: Long,
    val handId: String,
    val firstSequence: Long,
    val lastSequence: Long,
    val eventCount: Int,
    val headHash: String,
    val createdAt: Long,
)
