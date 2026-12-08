package com.lanholdem.core.history

import com.lanholdem.core.model.Street
import com.lanholdem.core.rules.EngineAction
import com.lanholdem.core.rules.EngineState
import com.lanholdem.core.rules.HandPhase
import com.lanholdem.core.rules.TableOrder

/** Converts immutable PokerEngine snapshots into history events without coupling the engine to persistence. */
object EngineHistoryAdapter {
    fun appendHandStart(builder: HandEventChainBuilder, state: EngineState): List<HandEventEnvelope> {
        val appended = mutableListOf<HandEventEnvelope>()
        appended += builder.append(
            HandStarted(
                players = state.players.map {
                    HistoryPlayer(it.id, it.nickname, it.seat, Math.addExact(it.stack, it.totalBet))
                },
                dealerSeat = state.dealerSeat,
                smallBlind = state.smallBlind,
                bigBlind = state.bigBlind,
            ),
        )
        state.players.sortedBy { it.seat }.forEach { player ->
            appended += builder.append(HoleCardsDealt(player.id, player.cards), actor = player.id)
        }
        val blinds = TableOrder.blindSeats(state.players.map { it.seat }, state.dealerSeat)
        listOf(blinds.smallBlindSeat to BlindKind.SMALL, blinds.bigBlindSeat to BlindKind.BIG).forEach { (seat, kind) ->
            val player = state.players.first { it.seat == seat }
            appended += builder.append(BlindPosted(player.id, kind, player.totalBet), actor = player.id)
        }
        return appended
    }

    fun appendActionTransition(
        builder: HandEventChainBuilder,
        before: EngineState,
        action: EngineAction,
        after: EngineState,
    ): List<HandEventEnvelope> {
        require(before.actingSeat != null)
        val actorBefore = before.players.first { it.seat == before.actingSeat }
        val actorAfter = after.players.first { it.id == actorBefore.id }
        val paid = actorAfter.totalBet - actorBefore.totalBet
        require(paid >= 0) { "Player total bet moved backwards" }
        val historyAction = when (action) {
            EngineAction.Fold -> HistoryAction.FOLD
            EngineAction.Check -> HistoryAction.CHECK
            EngineAction.Call -> HistoryAction.CALL
            is EngineAction.RaiseTo -> if (before.currentBet == 0L) HistoryAction.BET else HistoryAction.RAISE
            EngineAction.AllIn -> HistoryAction.ALL_IN
        }
        val appended = mutableListOf<HandEventEnvelope>()
        appended += builder.append(PlayerActed(actorBefore.id, historyAction, paid), actor = actorBefore.id)

        val dealt = after.board.drop(before.board.size)
        var offset = 0
        if (before.board.size < 3 && after.board.size >= 3) {
            appended += builder.append(StreetDealt(Street.FLOP, dealt.subList(offset, offset + 3)))
            offset += 3
        }
        if (before.board.size < 4 && after.board.size >= 4) {
            appended += builder.append(StreetDealt(Street.TURN, dealt.subList(offset, offset + 1)))
            offset += 1
        }
        if (before.board.size < 5 && after.board.size >= 5) {
            appended += builder.append(StreetDealt(Street.RIVER, dealt.subList(offset, offset + 1)))
        }

        if (after.phase == HandPhase.COMPLETE) {
            val awards = after.players.mapNotNull { finalPlayer ->
                val old = before.players.first { it.id == finalPlayer.id }
                val newlyCommitted = finalPlayer.totalBet - old.totalBet
                val stackBeforeAward = old.stack - newlyCommitted
                val award = finalPlayer.stack - stackBeforeAward
                if (award > 0) finalPlayer.id to award else null
            }.toMap()
            require(awards.isNotEmpty()) { "Completed transition has no award" }
            val shown = if (after.board.size == 5) {
                after.players.filterNot { it.folded }.associate { it.id to it.cards }
            } else emptyMap()
            appended += builder.append(PotAwarded(awards, shown))
            appended += builder.append(
                HandCompleted(
                    finalStacks = after.players.associate { it.id to it.stack },
                    winnerIds = after.winners,
                ),
            )
        }
        return appended
    }
}

object ReplayPackageManifests {
    fun fromEvents(events: List<HandEventEnvelope>, createdAt: Long): ReplayPackageManifest {
        require(events.isNotEmpty())
        require(HandEventHashing.verify(events) == ChainVerification.Valid) { "Cannot manifest an invalid chain" }
        val first = events.first()
        val last = events.last()
        return ReplayPackageManifest(
            schemaVersion = first.schemaVersion,
            roomId = first.roomId,
            epoch = first.epoch,
            handId = first.handId,
            firstSequence = first.sequence,
            lastSequence = last.sequence,
            eventCount = events.size,
            headHash = last.eventHash,
            createdAt = createdAt,
        )
    }
}
