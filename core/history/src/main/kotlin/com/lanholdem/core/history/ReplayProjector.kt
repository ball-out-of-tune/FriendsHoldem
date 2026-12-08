package com.lanholdem.core.history

import com.lanholdem.core.model.Card
import com.lanholdem.core.model.Street

data class ReplayPlayer(
    val playerId: String,
    val nickname: String,
    val seat: Int,
    val stack: Long,
    val committed: Long,
    val folded: Boolean,
    /** Empty means hidden or not yet dealt. */
    val holeCards: List<Card>,
)

data class ReplayFrame(
    val sequence: Long,
    val eventId: String,
    val eventType: HandEventType,
    val time: Long,
    val street: Street,
    val board: List<Card>,
    val players: List<ReplayPlayer>,
    val pot: Long,
    val awards: Map<String, Long>,
    val winnerIds: Set<String>,
    val completed: Boolean,
)

class ReplayReducer(
    private val visibility: ReplayVisibility,
    private val selfPlayerId: String? = null,
) {
    private data class MutablePlayer(
        val playerId: String,
        val nickname: String,
        val seat: Int,
        var stack: Long,
        var committed: Long = 0,
        var folded: Boolean = false,
        var holeCards: List<Card> = emptyList(),
    )

    private val players = linkedMapOf<String, MutablePlayer>()
    private val board = mutableListOf<Card>()
    private val publiclyRevealed = mutableSetOf<String>()
    private var street = Street.PRE_FLOP
    private var awards: Map<String, Long> = emptyMap()
    private var winners: Set<String> = emptySet()
    private var completed = false
    private var lastEnvelope: HandEventEnvelope? = null

    init {
        require(visibility != ReplayVisibility.SELF || !selfPlayerId.isNullOrBlank()) {
            "SELF replay requires selfPlayerId"
        }
    }

    fun reduce(envelope: HandEventEnvelope): ReplayFrame {
        validateNext(envelope)
        when (val payload = envelope.payload) {
            is HandStarted -> {
                require(players.isEmpty()) { "HandStarted can only occur once" }
                payload.players.sortedBy { it.seat }.forEach {
                    require(players.put(it.playerId, MutablePlayer(it.playerId, it.nickname, it.seat, it.startingStack)) == null)
                }
            }
            is HoleCardsDealt -> player(payload.playerId).holeCards = payload.cards.toList()
            is BlindPosted -> contribute(payload.playerId, payload.amount)
            is PlayerActed -> {
                val player = player(payload.playerId)
                if (payload.action == HistoryAction.FOLD) player.folded = true
                contribute(payload.playerId, payload.amount)
            }
            is StreetDealt -> {
                street = payload.street
                board += payload.cards
                require(board.distinct().size == board.size && board.size <= 5) { "Invalid board" }
            }
            is PotAwarded -> {
                payload.revealedHoleCards.forEach { (id, cards) ->
                    val dealt = player(id).holeCards
                    require(dealt.isEmpty() || dealt == cards) { "Revealed cards differ from dealt cards" }
                    if (dealt.isEmpty()) player(id).holeCards = cards
                    publiclyRevealed += id
                }
                awards = payload.awards.toSortedMap()
                awards.forEach { (id, amount) -> player(id).stack = Math.addExact(player(id).stack, amount) }
            }
            is HandCompleted -> {
                payload.finalStacks.forEach { (id, stack) -> player(id).stack = stack }
                winners = payload.winnerIds.toSortedSet()
                completed = true
                street = Street.COMPLETE
            }
        }
        lastEnvelope = envelope
        return frame(envelope)
    }

    private fun validateNext(envelope: HandEventEnvelope) {
        require(HandEventHashing.calculateHash(envelope) == envelope.eventHash) { "eventHash mismatch" }
        lastEnvelope?.let { previous ->
            require(envelope.roomId == previous.roomId && envelope.epoch == previous.epoch && envelope.handId == previous.handId) {
                "stream identity changed"
            }
            require(envelope.sequence == previous.sequence + 1) { "non-contiguous sequence" }
            require(envelope.previousHash == previous.eventHash) { "broken previousHash" }
        } ?: require(envelope.previousHash.isEmpty()) { "first previousHash must be empty" }
    }

    private fun contribute(playerId: String, amount: Long) {
        val player = player(playerId)
        require(amount <= player.stack) { "Contribution exceeds stack" }
        player.stack -= amount
        player.committed = Math.addExact(player.committed, amount)
    }

    private fun player(id: String): MutablePlayer = requireNotNull(players[id]) { "Unknown player: $id" }

    private fun frame(envelope: HandEventEnvelope): ReplayFrame = ReplayFrame(
        sequence = envelope.sequence,
        eventId = envelope.eventId,
        eventType = envelope.type,
        time = envelope.time,
        street = street,
        board = board.toList(),
        players = players.values.sortedBy { it.seat }.map { player ->
            ReplayPlayer(
                player.playerId, player.nickname, player.seat, player.stack, player.committed, player.folded,
                if (canSee(player.playerId)) player.holeCards.toList() else emptyList(),
            )
        },
        pot = players.values.sumOf { it.committed } - awards.values.sum(),
        awards = awards.toMap(),
        winnerIds = winners.toSet(),
        completed = completed,
    )

    private fun canSee(playerId: String): Boolean = when (visibility) {
        ReplayVisibility.PUBLIC -> playerId in publiclyRevealed
        ReplayVisibility.SELF -> playerId == selfPlayerId || playerId in publiclyRevealed
        ReplayVisibility.FULL -> true
    }
}

object ReplayProjector {
    fun project(
        events: List<HandEventEnvelope>,
        visibility: ReplayVisibility,
        selfPlayerId: String? = null,
    ): List<ReplayFrame> {
        val verification = HandEventHashing.verify(events)
        require(verification == ChainVerification.Valid) { "Invalid hand event chain: $verification" }
        val reducer = ReplayReducer(visibility, selfPlayerId)
        return events.map(reducer::reduce)
    }
}
