package com.lanholdem.core.rules

import com.lanholdem.core.model.Card

enum class HandCategory(val strength: Int) {
    HIGH_CARD(0), ONE_PAIR(1), TWO_PAIR(2), THREE_OF_A_KIND(3), STRAIGHT(4), FLUSH(5),
    FULL_HOUSE(6), FOUR_OF_A_KIND(7), STRAIGHT_FLUSH(8)
}

data class HandValue(
    val category: HandCategory,
    /** Tie breakers in descending significance, using rank values 2..14. */
    val kickers: List<Int>,
) : Comparable<HandValue> {
    override fun compareTo(other: HandValue): Int {
        category.strength.compareTo(other.category.strength).let { if (it != 0) return it }
        for (index in 0 until maxOf(kickers.size, other.kickers.size)) {
            val comparison = kickers.getOrElse(index) { 0 }.compareTo(other.kickers.getOrElse(index) { 0 })
            if (comparison != 0) return comparison
        }
        return 0
    }
}

object HandEvaluator {
    /**
     * Returns a category suitable for displaying currently visible cards without
     * weakening the strict 5-to-7-card contract of [evaluate].
     */
    fun visibleCategory(cards: Collection<Card>): HandCategory? {
        if (cards.distinct().size != cards.size) return null
        return when (cards.size) {
            2 -> if (cards.map { it.rank }.distinct().size == 1) HandCategory.ONE_PAIR else HandCategory.HIGH_CARD
            in 5..7 -> evaluate(cards).category
            else -> null
        }
    }

    fun evaluate(cards: Collection<Card>): HandValue {
        require(cards.size in 5..7) { "Hand evaluation requires 5 to 7 cards" }
        require(cards.distinct().size == cards.size) { "Cards must be unique" }
        val list = cards.toList()
        var best: HandValue? = null
        combinationsOfFive(list) { five ->
            val value = evaluateFive(five)
            if (best == null || value > best!!) best = value
        }
        return checkNotNull(best)
    }

    fun evaluateSeven(cards: Collection<Card>): HandValue {
        require(cards.size == 7) { "Seven-card evaluation requires exactly 7 cards" }
        return evaluate(cards)
    }

    private fun evaluateFive(cards: List<Card>): HandValue {
        val ranks = cards.map { it.rank.value }
        val counts = ranks.groupingBy { it }.eachCount()
        val groups = counts.entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenByDescending { it.key })
        val flush = cards.map { it.suit }.distinct().size == 1
        val straightHigh = straightHigh(ranks)

        if (flush && straightHigh != null) return HandValue(HandCategory.STRAIGHT_FLUSH, listOf(straightHigh))
        groups.firstOrNull { it.value == 4 }?.let { four ->
            return HandValue(HandCategory.FOUR_OF_A_KIND, listOf(four.key, groups.first { it.value == 1 }.key))
        }
        if (groups[0].value == 3 && groups[1].value == 2) {
            return HandValue(HandCategory.FULL_HOUSE, listOf(groups[0].key, groups[1].key))
        }
        if (flush) return HandValue(HandCategory.FLUSH, ranks.sortedDescending())
        if (straightHigh != null) return HandValue(HandCategory.STRAIGHT, listOf(straightHigh))
        groups.firstOrNull { it.value == 3 }?.let { three ->
            return HandValue(HandCategory.THREE_OF_A_KIND,
                listOf(three.key) + groups.filter { it.value == 1 }.map { it.key }.sortedDescending())
        }
        val pairs = groups.filter { it.value == 2 }.map { it.key }.sortedDescending()
        if (pairs.size == 2) {
            return HandValue(HandCategory.TWO_PAIR,
                listOf(pairs[0], pairs[1], groups.first { it.value == 1 }.key))
        }
        if (pairs.size == 1) {
            return HandValue(HandCategory.ONE_PAIR,
                listOf(pairs[0]) + groups.filter { it.value == 1 }.map { it.key }.sortedDescending())
        }
        return HandValue(HandCategory.HIGH_CARD, ranks.sortedDescending())
    }

    private fun straightHigh(ranks: List<Int>): Int? {
        val distinct = ranks.toSet()
        if (setOf(14, 2, 3, 4, 5).all { it in distinct }) return 5
        return distinct.sortedDescending().windowed(5).firstOrNull { it.first() - it.last() == 4 }?.first()
    }

    private inline fun combinationsOfFive(cards: List<Card>, consume: (List<Card>) -> Unit) {
        for (a in 0 until cards.size - 4)
            for (b in a + 1 until cards.size - 3)
                for (c in b + 1 until cards.size - 2)
                    for (d in c + 1 until cards.size - 1)
                        for (e in d + 1 until cards.size)
                            consume(listOf(cards[a], cards[b], cards[c], cards[d], cards[e]))
    }
}
