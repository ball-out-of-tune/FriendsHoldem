package com.lanholdem.core.rules

import com.lanholdem.core.model.Card
import com.lanholdem.core.model.Rank
import com.lanholdem.core.model.Suit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class HandEvaluatorTest {
    @Test fun `recognizes every hand category`() {
        val hands = listOf(
            "As Kd 9h 6c 3s" to HandCategory.HIGH_CARD,
            "As Ad 9h 6c 3s" to HandCategory.ONE_PAIR,
            "As Ad 9h 9c 3s" to HandCategory.TWO_PAIR,
            "As Ad Ah 6c 3s" to HandCategory.THREE_OF_A_KIND,
            "9s 8d 7h 6c 5s" to HandCategory.STRAIGHT,
            "As Js 9s 6s 3s" to HandCategory.FLUSH,
            "As Ad Ah 6c 6s" to HandCategory.FULL_HOUSE,
            "As Ad Ah Ac 3s" to HandCategory.FOUR_OF_A_KIND,
            "9s 8s 7s 6s 5s" to HandCategory.STRAIGHT_FLUSH,
        )
        for ((text, category) in hands) assertEquals(category, HandEvaluator.evaluate(cards(text)).category, text)
    }

    @Test fun `ace plays low only in wheel straight`() {
        val wheel = HandEvaluator.evaluate(cards("As 2d 3h 4c 5s"))
        val sixHigh = HandEvaluator.evaluate(cards("2s 3d 4h 5c 6s"))
        assertEquals(HandCategory.STRAIGHT, wheel.category)
        assertEquals(listOf(5), wheel.kickers)
        assertTrue(sixHigh > wheel)
    }

    @Test fun `chooses best five from seven cards`() {
        val result = HandEvaluator.evaluateSeven(cards("As Ah Ad Kc Kd 2s 3h"))
        assertEquals(HandCategory.FULL_HOUSE, result.category)
        assertEquals(listOf(14, 13), result.kickers)
    }

    @Test fun `ties compare equal regardless of suits`() {
        val left = HandEvaluator.evaluate(cards("As Kd Qh Jc 9s 4d 2c"))
        val right = HandEvaluator.evaluate(cards("Ah Ks Qd Js 9c 4h 2d"))
        assertEquals(left, right)
        assertEquals(0, left.compareTo(right))
    }

    @Test fun `category and kickers determine ordering`() {
        assertTrue(HandEvaluator.evaluate(cards("2s 2d 2h 3c 3s")) > HandEvaluator.evaluate(cards("As Ks Qs Js 9s")))
        assertTrue(HandEvaluator.evaluate(cards("As Ad Kh Qc Js")) > HandEvaluator.evaluate(cards("Ks Kd Ah Qc Js")))
        assertTrue(HandEvaluator.evaluate(cards("As Ad Kh Kc Qs")) > HandEvaluator.evaluate(cards("As Ad Qh Qc Ks")))
    }

    @Test fun `visible category handles hole cards and complete hands`() {
        assertEquals(HandCategory.HIGH_CARD, HandEvaluator.visibleCategory(cards("As Kd")))
        assertEquals(HandCategory.ONE_PAIR, HandEvaluator.visibleCategory(cards("As Ad")))
        assertEquals(HandCategory.STRAIGHT, HandEvaluator.visibleCategory(cards("9s 8d 7h 6c 5s")))
        assertEquals(HandCategory.FLUSH, HandEvaluator.visibleCategory(cards("As Js 9s 6s 3s 2d")))
        assertEquals(HandCategory.FULL_HOUSE, HandEvaluator.visibleCategory(cards("As Ah Ad Kc Kd 2s 3h")))
    }

    @Test fun `visible category safely rejects unsupported or duplicate cards`() {
        assertNull(HandEvaluator.visibleCategory(emptyList()))
        assertNull(HandEvaluator.visibleCategory(cards("As")))
        assertNull(HandEvaluator.visibleCategory(cards("As Kd Qh")))
        assertNull(HandEvaluator.visibleCategory(cards("As Kd Qh Jc")))
        assertNull(HandEvaluator.visibleCategory(cards("As Kd Qh Jc 9s 8d 7h 6c")))
        assertNull(HandEvaluator.visibleCategory(cards("As As")))
        assertNull(HandEvaluator.visibleCategory(cards("As As Qs Js 9s")))
    }

    @Test fun `rejects duplicate and wrong card counts`() {
        assertFailsWith<IllegalArgumentException> { HandEvaluator.evaluate(cards("As Ks Qs Js")) }
        assertFailsWith<IllegalArgumentException> { HandEvaluator.evaluate(cards("As As Qs Js 9s")) }
    }

    private fun cards(value: String): List<Card> = value.split(' ').map(::card)
    private fun card(value: String): Card {
        val rank = when (value[0]) {
            '2' -> Rank.TWO; '3' -> Rank.THREE; '4' -> Rank.FOUR; '5' -> Rank.FIVE
            '6' -> Rank.SIX; '7' -> Rank.SEVEN; '8' -> Rank.EIGHT; '9' -> Rank.NINE
            'T' -> Rank.TEN; 'J' -> Rank.JACK; 'Q' -> Rank.QUEEN; 'K' -> Rank.KING; else -> Rank.ACE
        }
        val suit = when (value[1]) { 'c' -> Suit.CLUBS; 'd' -> Suit.DIAMONDS; 'h' -> Suit.HEARTS; else -> Suit.SPADES }
        return Card(rank, suit)
    }
}
