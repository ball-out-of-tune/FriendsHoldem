package com.lanholdem.core.history

import com.lanholdem.core.model.Card
import com.lanholdem.core.model.Rank
import com.lanholdem.core.model.Street
import com.lanholdem.core.model.Suit
import com.lanholdem.core.rules.EngineAction
import com.lanholdem.core.rules.PokerEngine
import com.lanholdem.core.rules.TablePlayer
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HistoryCoreTest {
    private val aceSpades = Card(Rank.ACE, Suit.SPADES)
    private val aceHearts = Card(Rank.ACE, Suit.HEARTS)
    private val kingSpades = Card(Rank.KING, Suit.SPADES)
    private val kingHearts = Card(Rank.KING, Suit.HEARTS)

    @Test fun `tampering with payload is detected`() {
        val builder = builder()
        builder.append(started())
        builder.append(BlindPosted("a", BlindKind.SMALL, 5), actor = "a")
        assertEquals(ChainVerification.Valid, HandEventHashing.verify(builder.events))

        val tampered = builder.events.toMutableList()
        tampered[1] = tampered[1].copy(payload = BlindPosted("a", BlindKind.SMALL, 6))
        val invalid = assertIs<ChainVerification.Invalid>(HandEventHashing.verify(tampered))
        assertEquals(1, invalid.eventIndex)
        assertEquals("eventHash mismatch", invalid.reason)
    }

    @Test fun `canonical hash ignores map insertion order`() {
        val first = builder().apply {
            append(started())
            append(PotAwarded(linkedMapOf("b" to 5L, "a" to 10L)))
        }.events.last()
        val second = builder().apply {
            append(started())
            append(PotAwarded(linkedMapOf("a" to 10L, "b" to 5L)))
        }.events.last()
        assertEquals(first.eventHash, second.eventHash)
        assertTrue(HandEventHashing.canonicalBytes(first).contentEquals(HandEventHashing.canonicalBytes(second)))
    }

    @Test fun `missing or reordered events fail chain verification and projection`() {
        val events = builder().apply {
            append(started())
            append(HoleCardsDealt("a", listOf(aceSpades, aceHearts)), actor = "a")
            append(HoleCardsDealt("b", listOf(kingSpades, kingHearts)), actor = "b")
        }.events
        val missing = listOf(events[0], events[2])
        assertIs<ChainVerification.Invalid>(HandEventHashing.verify(missing))
        assertFailsWith<IllegalArgumentException> { ReplayProjector.project(missing, ReplayVisibility.FULL) }

        val reordered = listOf(events[0], events[2], events[1])
        assertIs<ChainVerification.Invalid>(HandEventHashing.verify(reordered))
    }

    @Test fun `public self and full visibility do not leak private cards`() {
        val events = builder().apply {
            append(started())
            append(HoleCardsDealt("a", listOf(aceSpades, aceHearts)), actor = "a")
            append(HoleCardsDealt("b", listOf(kingSpades, kingHearts)), actor = "b")
            append(BlindPosted("a", BlindKind.SMALL, 5), actor = "a")
            append(BlindPosted("b", BlindKind.BIG, 10), actor = "b")
            append(PotAwarded(mapOf("a" to 15), revealedHoleCards = mapOf("a" to listOf(aceSpades, aceHearts))))
            append(HandCompleted(mapOf("a" to 110, "b" to 90), setOf("a")))
        }.events

        val public = ReplayProjector.project(events, ReplayVisibility.PUBLIC).last().players.associateBy { it.playerId }
        assertEquals(listOf(aceSpades, aceHearts), public.getValue("a").holeCards)
        assertTrue(public.getValue("b").holeCards.isEmpty())

        val self = ReplayProjector.project(events, ReplayVisibility.SELF, "b").last().players.associateBy { it.playerId }
        assertEquals(listOf(aceSpades, aceHearts), self.getValue("a").holeCards)
        assertEquals(listOf(kingSpades, kingHearts), self.getValue("b").holeCards)

        val fullBeforeReveal = ReplayProjector.project(events.take(3), ReplayVisibility.FULL).last().players.associateBy { it.playerId }
        assertEquals(listOf(aceSpades, aceHearts), fullBeforeReveal.getValue("a").holeCards)
        assertEquals(listOf(kingSpades, kingHearts), fullBeforeReveal.getValue("b").holeCards)

        val publicBeforeReveal = ReplayProjector.project(events.take(3), ReplayVisibility.PUBLIC).last()
        assertTrue(publicBeforeReveal.players.all { it.holeCards.isEmpty() })
    }

    @Test fun `all in runout emits each street and produces complete replay frames`() {
        val players = listOf(TablePlayer("a", "Ada", 0, 100), TablePlayer("b", "Ben", 1, 100))
        val deck = deterministicDeck()
        var state = PokerEngine.startHand(players, 5, 10, deck = deck)
        val builder = builder()
        EngineHistoryAdapter.appendHandStart(builder, state)

        val beforeAllIn = state
        state = PokerEngine.act(state, 0, EngineAction.AllIn)
        EngineHistoryAdapter.appendActionTransition(builder, beforeAllIn, EngineAction.AllIn, state)

        val beforeCall = state
        state = PokerEngine.act(state, 1, EngineAction.Call)
        val transition = EngineHistoryAdapter.appendActionTransition(builder, beforeCall, EngineAction.Call, state)

        assertEquals(
            listOf(
                HandEventType.PLAYER_ACTED,
                HandEventType.STREET_DEALT,
                HandEventType.STREET_DEALT,
                HandEventType.STREET_DEALT,
                HandEventType.POT_AWARDED,
                HandEventType.HAND_COMPLETED,
            ),
            transition.map { it.type },
        )
        val frames = ReplayProjector.project(builder.events, ReplayVisibility.PUBLIC)
        assertEquals(builder.events.size, frames.size)
        assertEquals(listOf(Street.FLOP, Street.TURN, Street.RIVER), frames.filter { it.eventType == HandEventType.STREET_DEALT }.map { it.street })
        assertEquals(listOf(3, 4, 5), frames.filter { it.eventType == HandEventType.STREET_DEALT }.map { it.board.size })
        assertTrue(frames.last().completed)
        assertEquals(Street.COMPLETE, frames.last().street)
        assertEquals(0, frames.last().pot)
        assertEquals(200, frames.last().players.sumOf { it.stack })
        assertTrue(frames.last().players.all { it.holeCards.size == 2 }) // showdown is public
        assertEquals(ChainVerification.Valid, HandEventHashing.verify(builder.events))

        val manifest = ReplayPackageManifests.fromEvents(builder.events, createdAt = 999)
        assertEquals(builder.events.size, manifest.eventCount)
        assertEquals(builder.events.last().eventHash, manifest.headHash)
    }

    @Test fun `history JSON round trip preserves verified chain`() {
        val events = builder().apply {
            append(started())
            append(HoleCardsDealt("a", listOf(aceSpades, aceHearts)), actor = "a")
        }.events
        val decoded = HistoryJson.decodeEvents(HistoryJson.encode(events))
        assertEquals(events, decoded)
        assertEquals(ChainVerification.Valid, HandEventHashing.verify(decoded))
    }

    private fun builder() = HandEventChainBuilder(
        roomId = "room", epoch = 3, handId = "hand-7",
        eventIdFactory = { "event-$it" }, timeFactory = { 1234 },
    )

    private fun started() = HandStarted(
        listOf(HistoryPlayer("a", "Ada", 0, 100), HistoryPlayer("b", "Ben", 1, 100)),
        dealerSeat = 0, smallBlind = 5, bigBlind = 10,
    )

    private fun deterministicDeck(): List<Card> = buildList {
        Suit.entries.forEach { suit -> Rank.entries.forEach { rank -> add(Card(rank, suit)) } }
    }
}
