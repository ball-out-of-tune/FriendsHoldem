package com.friendholdem.lan.ui.table

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardDiffTest {
    @Test fun firstObservationNeverReplaysExistingBoard() {
        assertTrue(boardCardTransitions(emptyList(), listOf("Ah", "Kd", "2c"), firstObservation = true).isEmpty())
    }

    @Test fun normalStreetsDealOnlyNewCardsInOrder() {
        assertEquals(listOf(0, 1, 2), boardCardTransitions(emptyList(), listOf("Ah", "Kd", "2c")).map { it.index })
        assertEquals(listOf(3), boardCardTransitions(listOf("Ah", "Kd", "2c"), listOf("Ah", "Kd", "2c", "Ts")).map { it.index })
        assertEquals(listOf(4), boardCardTransitions(listOf("Ah", "Kd", "2c", "Ts"), listOf("Ah", "Kd", "2c", "Ts", "9h")).map { it.index })
    }

    @Test fun runoutFromZeroToFiveIsSequential() {
        val cards = listOf("Ah", "Kd", "2c", "Ts", "9h")
        val transitions = boardCardTransitions(emptyList(), cards)
        assertEquals((0..4).toList(), transitions.map { it.index })
        assertEquals(cards, transitions.map { it.to })
    }

    @Test fun changedVisibleCardProducesFlip() {
        val transition = boardCardTransitions(listOf("Ah"), listOf("As")).single()
        assertEquals("Ah", transition.from)
        assertEquals("As", transition.to)
    }
}
