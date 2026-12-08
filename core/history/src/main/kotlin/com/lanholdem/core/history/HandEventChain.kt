package com.lanholdem.core.history

import com.lanholdem.core.model.Card
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

object HandEventHashing {
    /** Binary, length-prefixed encoding; independent of locale, JSON settings and map insertion order. */
    fun canonicalBytes(envelope: HandEventEnvelope): ByteArray = canonicalBytes(
        schemaVersion = envelope.schemaVersion,
        roomId = envelope.roomId,
        epoch = envelope.epoch,
        handId = envelope.handId,
        sequence = envelope.sequence,
        eventId = envelope.eventId,
        time = envelope.time,
        actor = envelope.actor,
        type = envelope.type,
        payload = envelope.payload,
        previousHash = envelope.previousHash,
    )

    fun calculateHash(envelope: HandEventEnvelope): String = sha256(canonicalBytes(envelope))

    fun verify(events: List<HandEventEnvelope>): ChainVerification {
        if (events.isEmpty()) return ChainVerification.Valid
        val first = events.first()
        val eventIds = HashSet<String>()
        events.forEachIndexed { index, event ->
            if (!eventIds.add(event.eventId)) return ChainVerification.Invalid(index, "duplicate eventId")
            if (event.roomId != first.roomId || event.epoch != first.epoch || event.handId != first.handId ||
                event.schemaVersion != first.schemaVersion
            ) return ChainVerification.Invalid(index, "stream identity changed")
            if (index == 0) {
                if (event.previousHash.isNotEmpty()) return ChainVerification.Invalid(index, "first previousHash must be empty")
            } else {
                val previous = events[index - 1]
                if (event.sequence != previous.sequence + 1) return ChainVerification.Invalid(index, "non-contiguous sequence")
                if (event.previousHash != previous.eventHash) return ChainVerification.Invalid(index, "broken previousHash")
            }
            if (!constantTimeEquals(event.eventHash, calculateHash(event))) {
                return ChainVerification.Invalid(index, "eventHash mismatch")
            }
        }
        return ChainVerification.Valid
    }

    internal fun create(
        schemaVersion: Int,
        roomId: String,
        epoch: Long,
        handId: String,
        sequence: Long,
        eventId: String,
        time: Long,
        actor: String?,
        payload: HandEventPayload,
        previousHash: String,
    ): HandEventEnvelope {
        val unhashed = HandEventEnvelope(
            schemaVersion, roomId, epoch, handId, sequence, eventId, time, actor,
            payload.type, payload, previousHash, "",
        )
        return unhashed.copy(eventHash = calculateHash(unhashed))
    }

    private fun canonicalBytes(
        schemaVersion: Int,
        roomId: String,
        epoch: Long,
        handId: String,
        sequence: Long,
        eventId: String,
        time: Long,
        actor: String?,
        type: HandEventType,
        payload: HandEventPayload,
        previousHash: String,
    ): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(schemaVersion)
            out.text(roomId); out.writeLong(epoch); out.text(handId); out.writeLong(sequence)
            out.text(eventId); out.writeLong(time); out.nullableText(actor)
            out.text(type.name); out.payload(payload); out.text(previousHash)
        }
        return bytes.toByteArray()
    }

    private fun DataOutputStream.payload(payload: HandEventPayload) {
        when (payload) {
            is HandStarted -> {
                writeInt(payload.players.size)
                payload.players.sortedBy { it.seat }.forEach {
                    text(it.playerId); text(it.nickname); writeInt(it.seat); writeLong(it.startingStack)
                }
                writeInt(payload.dealerSeat); writeLong(payload.smallBlind); writeLong(payload.bigBlind)
            }
            is HoleCardsDealt -> { text(payload.playerId); cards(payload.cards) }
            is BlindPosted -> { text(payload.playerId); text(payload.kind.name); writeLong(payload.amount) }
            is PlayerActed -> { text(payload.playerId); text(payload.action.name); writeLong(payload.amount) }
            is StreetDealt -> { text(payload.street.name); cards(payload.cards) }
            is PotAwarded -> {
                writeInt(payload.awards.size)
                payload.awards.toSortedMap().forEach { (id, amount) -> text(id); writeLong(amount) }
                writeInt(payload.revealedHoleCards.size)
                payload.revealedHoleCards.toSortedMap().forEach { (id, cards) -> text(id); cards(cards) }
            }
            is HandCompleted -> {
                writeInt(payload.finalStacks.size)
                payload.finalStacks.toSortedMap().forEach { (id, stack) -> text(id); writeLong(stack) }
                writeInt(payload.winnerIds.size)
                payload.winnerIds.sorted().forEach { text(it) }
            }
        }
    }

    private fun DataOutputStream.cards(cards: List<Card>) {
        writeInt(cards.size)
        cards.forEach { text(it.rank.name); text(it.suit.name) }
    }

    private fun DataOutputStream.text(value: String) {
        val encoded = value.toByteArray(StandardCharsets.UTF_8)
        writeInt(encoded.size)
        write(encoded)
    }

    private fun DataOutputStream.nullableText(value: String?) {
        writeBoolean(value != null)
        if (value != null) text(value)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun constantTimeEquals(left: String, right: String): Boolean = MessageDigest.isEqual(
        left.toByteArray(StandardCharsets.US_ASCII), right.toByteArray(StandardCharsets.US_ASCII),
    )
}

sealed interface ChainVerification {
    data object Valid : ChainVerification
    data class Invalid(val eventIndex: Int, val reason: String) : ChainVerification
}

class HandEventChainBuilder(
    private val roomId: String,
    private val epoch: Long,
    private val handId: String,
    private val schemaVersion: Int = 1,
    firstSequence: Long = 0,
    private val eventIdFactory: (Long) -> String = { sequence -> "$handId:$sequence" },
    private val timeFactory: () -> Long = System::currentTimeMillis,
) {
    private var nextSequence = firstSequence
    private var previousHash = ""
    private val mutableEvents = mutableListOf<HandEventEnvelope>()
    val events: List<HandEventEnvelope> get() = mutableEvents.toList()

    fun append(payload: HandEventPayload, actor: String? = null, time: Long = timeFactory()): HandEventEnvelope {
        val sequence = nextSequence++
        val event = HandEventHashing.create(
            schemaVersion, roomId, epoch, handId, sequence, eventIdFactory(sequence), time,
            actor, payload, previousHash,
        )
        mutableEvents += event
        previousHash = event.eventHash
        return event
    }
}
