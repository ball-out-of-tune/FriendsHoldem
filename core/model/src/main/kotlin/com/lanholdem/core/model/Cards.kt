package com.lanholdem.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class Suit { CLUBS, DIAMONDS, HEARTS, SPADES }

@Serializable
enum class Rank(val value: Int) {
    TWO(2), THREE(3), FOUR(4), FIVE(5), SIX(6), SEVEN(7), EIGHT(8), NINE(9), TEN(10),
    JACK(11), QUEEN(12), KING(13), ACE(14);

    companion object {
        fun fromValue(value: Int): Rank = entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Rank value must be in 2..14: $value")
    }
}

@Serializable
data class Card(val rank: Rank, val suit: Suit)
