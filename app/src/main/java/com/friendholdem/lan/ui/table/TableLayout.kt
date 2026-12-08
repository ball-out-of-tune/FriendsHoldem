package com.friendholdem.lan.ui.table

/** Legacy full-ring anchors, ordered clockwise with the local player at bottom center. */
fun tableSeatAnchors(playerCount: Int, orientation: TableOrientation): List<SeatAnchor> {
    require(playerCount in 2..9) { "A table supports 2 to 9 players" }
    return listOf(SeatAnchor(.5f, .93f)) + opponentSeatAnchors(playerCount, orientation)
}

/**
 * Stable opponent-only anchors. The local player lives in a separate SelfPanel and is never
 * positioned in the table scene, preventing cards/stack/action controls from overlapping.
 */
fun opponentSeatAnchors(playerCount: Int, orientation: TableOrientation): List<SeatAnchor> {
    require(playerCount in 2..9) { "A table supports 2 to 9 players" }
    val portrait = when (playerCount) {
        2 -> listOf(SeatAnchor(.50f, .18f))
        3 -> listOf(SeatAnchor(.22f, .20f), SeatAnchor(.78f, .20f))
        4 -> listOf(SeatAnchor(.14f, .55f), SeatAnchor(.50f, .18f), SeatAnchor(.86f, .55f))
        5 -> listOf(SeatAnchor(.14f, .68f), SeatAnchor(.20f, .21f), SeatAnchor(.80f, .21f), SeatAnchor(.86f, .68f))
        6 -> listOf(SeatAnchor(.12f, .70f), SeatAnchor(.16f, .29f), SeatAnchor(.50f, .18f), SeatAnchor(.84f, .29f), SeatAnchor(.88f, .70f))
        7 -> listOf(SeatAnchor(.12f, .70f), SeatAnchor(.10f, .43f), SeatAnchor(.24f, .18f), SeatAnchor(.76f, .18f), SeatAnchor(.90f, .43f), SeatAnchor(.88f, .70f))
        8 -> listOf(SeatAnchor(.12f, .72f), SeatAnchor(.10f, .47f), SeatAnchor(.17f, .22f), SeatAnchor(.50f, .17f), SeatAnchor(.83f, .22f), SeatAnchor(.90f, .47f), SeatAnchor(.88f, .72f))
        else -> listOf(SeatAnchor(.12f, .73f), SeatAnchor(.09f, .49f), SeatAnchor(.15f, .25f), SeatAnchor(.37f, .17f), SeatAnchor(.63f, .17f), SeatAnchor(.85f, .25f), SeatAnchor(.91f, .49f), SeatAnchor(.88f, .73f))
    }
    if (orientation == TableOrientation.Portrait) return portrait
    // Landscape has more horizontal room and less vertical room.
    return portrait.map { SeatAnchor(.5f + (it.x - .5f) * 1.06f, .5f + (it.y - .5f) * .88f) }
}
