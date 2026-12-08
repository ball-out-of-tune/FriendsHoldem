package com.friendholdem.lan.ui.table

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TableLayoutTest {
    @Test fun everySupportedPlayerCountHasStableBoundedAnchors() {
        TableOrientation.entries.forEach { orientation ->
            (2..9).forEach { count ->
                val first = tableSeatAnchors(count, orientation)
                assertEquals(first, tableSeatAnchors(count, orientation))
                assertEquals(count, first.size)
                assertTrue(first.all { it.x in 0f..1f && it.y in 0f..1f })
                assertEquals(count, first.distinct().size)
                assertTrue(first.first().y > .85f)
            }
        }
    }

    @Test fun opponentAnchorsStayInsideSafePortraitBand() {
        (2..9).forEach { count ->
            val anchors = opponentSeatAnchors(count, TableOrientation.Portrait)
            assertEquals(count - 1, anchors.size)
            assertTrue(anchors.all { it.x in .08f..0.92f && it.y in .15f..0.75f })
            anchors.forEachIndexed { index, left ->
                anchors.drop(index + 1).forEach { right ->
                    val separated = kotlin.math.abs(left.x - right.x) >= .08f || kotlin.math.abs(left.y - right.y) >= .16f
                    assertTrue("overlapping anchors for $count players: $left / $right", separated)
                }
            }
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsupportedCounts() { tableSeatAnchors(10, TableOrientation.Portrait) }

    @Test fun headsUpButtonIsAlsoSmallBlind() {
        assertEquals(mapOf(2 to "D/SB", 7 to "BB"), blindMarkers(listOf(2, 7), 2))
    }
}
