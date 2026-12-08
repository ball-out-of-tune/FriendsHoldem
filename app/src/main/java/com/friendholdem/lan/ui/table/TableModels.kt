package com.friendholdem.lan.ui.table

import com.friendholdem.protocol.CardVisibility
import com.friendholdem.protocol.TableEvent
import com.friendholdem.protocol.TableEventKind

data class TableSeatUi(
    val id: String,
    val nickname: String,
    val seat: Int,
    val chips: Long,
    val streetBet: Long = 0,
    val folded: Boolean = false,
    val allIn: Boolean = false,
    val connected: Boolean = true,
    val cards: List<String?> = emptyList(),
    val cardVisibility: CardVisibility = CardVisibility.HIDDEN,
    val participation: String? = null,
)

enum class TableOrientation { Portrait, Landscape }

enum class SeatStatus { Ready, Folded, AllIn, Offline, SittingOut }

internal fun seatStatus(player: TableSeatUi): SeatStatus = when {
    player.folded -> SeatStatus.Folded
    player.allIn -> SeatStatus.AllIn
    !player.connected -> SeatStatus.Offline
    !participationAllowsAction(player.participation) -> SeatStatus.SittingOut
    else -> SeatStatus.Ready
}

data class SeatAnchor(val x: Float, val y: Float)

data class BoardCardTransition(val index: Int, val from: String?, val to: String, val order: Int)

data class PlayerActionUi(val action: String, val amount: Long?, val sequence: Long)

internal fun latestPlayerActions(events: List<TableEvent>, handId: Long?): Map<String, PlayerActionUi> {
    if (handId == null) return emptyMap()
    val sameHand = events.filter { it.handId == handId }
    val streetStart = sameHand.indexOfLast { it.kind == TableEventKind.STREET_DEALT }
    return sameHand.drop(streetStart + 1)
        .filter { it.kind == TableEventKind.PLAYER_ACTED && it.playerId != null && it.action != null }
        .associate { checkNotNull(it.playerId) to PlayerActionUi(checkNotNull(it.action), it.amount, it.sequence) }
}

/**
 * Reads fields introduced by newer protocol versions without making this client source depend on
 * that protocol release. Once the generated model exposes the getter this starts returning it;
 * old protocol artifacts safely return null.
 */
internal fun Any.forwardCompatibleString(getter: String): String? = runCatching {
    javaClass.methods.firstOrNull { it.name == getter && it.parameterCount == 0 }?.invoke(this)?.toString()
}.getOrNull()

internal fun Any.forwardCompatibleLong(getter: String): Long? = runCatching {
    (javaClass.methods.firstOrNull { it.name == getter && it.parameterCount == 0 }?.invoke(this) as? Number)?.toLong()
}.getOrNull()

internal fun participationAllowsAction(participation: String?): Boolean = when (participation?.uppercase()) {
    null, "ACTIVE", "PLAYING", "IN_HAND" -> true
    else -> false
}

internal fun shouldRenderActionBar(
    phase: String,
    actingPlayerId: String?,
    localPlayerId: String?,
    participation: String?,
): Boolean = !phase.equals("COMPLETE", ignoreCase = true) &&
    localPlayerId != null && actingPlayerId == localPlayerId && participationAllowsAction(participation)

internal fun blindMarkers(seats: List<Int>, dealerSeat: Int?): Map<Int, String> {
    if (dealerSeat == null || seats.size < 2) return emptyMap()
    val clockwise = seats.distinct().sorted()
    val dealerIndex = clockwise.indexOf(dealerSeat).takeIf { it >= 0 } ?: return emptyMap()
    val small = if (clockwise.size == 2) dealerSeat else clockwise[(dealerIndex + 1) % clockwise.size]
    val big = clockwise[(clockwise.indexOf(small) + 1) % clockwise.size]
    return buildMap {
        put(dealerSeat, "D")
        put(small, if (small == dealerSeat) "D/SB" else "SB")
        put(big, "BB")
    }
}
