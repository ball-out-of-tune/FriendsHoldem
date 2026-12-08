package com.friendholdem.lan.ui.table

/** Returns only cards that must be dealt or flipped. First observations are deliberately static. */
fun boardCardTransitions(
    previous: List<String>,
    current: List<String>,
    firstObservation: Boolean = false,
): List<BoardCardTransition> {
    if (firstObservation || current.isEmpty()) return emptyList()
    return current.mapIndexedNotNull { index, card ->
        val old = previous.getOrNull(index)
        if (old == card) null else BoardCardTransition(index, old, card, index)
    }.sortedBy(BoardCardTransition::order)
}
