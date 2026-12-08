package com.friendholdem.protocol

import com.lanholdem.core.model.Card
import com.lanholdem.core.model.Rank
import com.lanholdem.core.model.Suit

/** Converts cards to and from the compact representation used on the wire. */
object ProtocolCardCodec {
    fun encode(card: Card): String = buildString(2) {
        append(
            when (card.rank) {
                Rank.TWO -> '2'
                Rank.THREE -> '3'
                Rank.FOUR -> '4'
                Rank.FIVE -> '5'
                Rank.SIX -> '6'
                Rank.SEVEN -> '7'
                Rank.EIGHT -> '8'
                Rank.NINE -> '9'
                Rank.TEN -> 'T'
                Rank.JACK -> 'J'
                Rank.QUEEN -> 'Q'
                Rank.KING -> 'K'
                Rank.ACE -> 'A'
            },
        )
        append(
            when (card.suit) {
                Suit.CLUBS -> 'C'
                Suit.DIAMONDS -> 'D'
                Suit.HEARTS -> 'H'
                Suit.SPADES -> 'S'
            },
        )
    }

    fun decode(value: String): Card {
        require(value.length == 2) { "Card must contain exactly two characters" }
        val rank = when (value[0].uppercaseChar()) {
            '2' -> Rank.TWO
            '3' -> Rank.THREE
            '4' -> Rank.FOUR
            '5' -> Rank.FIVE
            '6' -> Rank.SIX
            '7' -> Rank.SEVEN
            '8' -> Rank.EIGHT
            '9' -> Rank.NINE
            'T' -> Rank.TEN
            'J' -> Rank.JACK
            'Q' -> Rank.QUEEN
            'K' -> Rank.KING
            'A' -> Rank.ACE
            else -> throw IllegalArgumentException("Invalid card rank: ${value[0]}")
        }
        val suit = when (value[1].uppercaseChar()) {
            'C' -> Suit.CLUBS
            'D' -> Suit.DIAMONDS
            'H' -> Suit.HEARTS
            'S' -> Suit.SPADES
            else -> throw IllegalArgumentException("Invalid card suit: ${value[1]}")
        }
        return Card(rank, suit)
    }
}
