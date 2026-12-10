package com.friendholdem.tournament

import com.friendholdem.protocol.Protocol
import com.friendholdem.protocol.RoomConfig
import com.friendholdem.protocol.RoomGameMode
import com.friendholdem.protocol.TournamentBlindLevel
import com.friendholdem.protocol.TournamentConfig
import com.friendholdem.protocol.TournamentSnapshot
import com.friendholdem.protocol.TournamentStanding
import com.friendholdem.protocol.TournamentStatus
import kotlinx.serialization.Serializable

const val SMALL_TOURNAMENT_PRESET_ID = "SMALL_TOURNAMENT_4_TO_5"
const val TOURNAMENT_LEVEL_MILLIS = 15 * 60_000L
const val TOURNAMENT_REBUY_MILLIS = 45 * 60_000L
const val TOURNAMENT_REBUY_AMOUNT = 10_000L

object SmallTournamentPreset {
    val blindLevels = listOf(
        TournamentBlindLevel(50, 100),
        TournamentBlindLevel(100, 200),
        TournamentBlindLevel(150, 300),
        TournamentBlindLevel(200, 400),
        TournamentBlindLevel(300, 600),
        TournamentBlindLevel(500, 1_000),
    )

    val tournament = TournamentConfig(
        presetId = SMALL_TOURNAMENT_PRESET_ID,
        levelDurationMillis = TOURNAMENT_LEVEL_MILLIS,
        blindLevels = blindLevels,
        rebuyDurationMillis = TOURNAMENT_REBUY_MILLIS,
        rebuyAmount = TOURNAMENT_REBUY_AMOUNT,
    )

    fun roomConfig() = RoomConfig(
        gameMode = RoomGameMode.KNOCKOUT,
        initialStack = TOURNAMENT_REBUY_AMOUNT,
        smallBlind = blindLevels.first().smallBlind,
        bigBlind = blindLevels.first().bigBlind,
        maxPlayers = Protocol.MAX_PLAYERS,
        rulesVersion = 2,
        tournament = tournament,
    )

    fun isExact(config: RoomConfig): Boolean = config == roomConfig()
}

@Serializable
data class TournamentEntrant(
    val playerId: String,
    val seat: Int,
)

@Serializable
data class TournamentElimination(
    val playerId: String,
    val handNumber: Long,
    /** Lower order was eliminated earlier and receives the lower final place. */
    val order: Long,
)

@Serializable
data class TournamentState(
    val status: TournamentStatus = TournamentStatus.NOT_STARTED,
    val entrants: List<TournamentEntrant> = emptyList(),
    val accumulatedActiveMillis: Long = 0,
    val appliedLevelIndex: Int = 0,
    val eliminations: List<TournamentElimination> = emptyList(),
    val championPlayerId: String? = null,
    val preHandStacks: Map<String, Long> = emptyMap(),
    val handDealerSeat: Int? = null,
) {
    init {
        require(accumulatedActiveMillis >= 0)
        require(appliedLevelIndex >= 0)
        require(entrants.map { it.playerId }.distinct().size == entrants.size)
        require(entrants.map { it.seat }.distinct().size == entrants.size)
        require(eliminations.map { it.playerId }.distinct().size == eliminations.size)
    }
}

object TournamentPolicy {
    fun levelIndex(config: TournamentConfig, activeElapsedMillis: Long): Int =
        (activeElapsedMillis.coerceAtLeast(0) / config.levelDurationMillis)
            .toInt().coerceAtMost(config.blindLevels.lastIndex)

    fun level(config: TournamentConfig, activeElapsedMillis: Long): TournamentBlindLevel =
        config.blindLevels[levelIndex(config, activeElapsedMillis)]

    fun nextLevelAt(config: TournamentConfig, activeElapsedMillis: Long): Long? {
        val index = levelIndex(config, activeElapsedMillis)
        return if (index >= config.blindLevels.lastIndex) null else (index + 1L) * config.levelDurationMillis
    }

    fun rebuysOpen(config: TournamentConfig, activeElapsedMillis: Long): Boolean =
        activeElapsedMillis < config.rebuyDurationMillis

    fun placementShares(entrantCount: Int): Map<Int, Int> = when (entrantCount) {
        4 -> mapOf(1 to 70, 2 to 30)
        5 -> mapOf(1 to 60, 2 to 30, 3 to 10)
        else -> emptyMap()
    }

    fun lockRoster(players: List<Pair<String, Int>>, preHandStacks: Map<String, Long>, dealerSeat: Int?): TournamentState {
        require(players.size in 2..Protocol.MAX_PLAYERS)
        return TournamentState(
            status = TournamentStatus.RUNNING,
            entrants = players.map { TournamentEntrant(it.first, it.second) },
            preHandStacks = preHandStacks,
            handDealerSeat = dealerSeat,
        )
    }

    fun beginHand(
        state: TournamentState,
        stacks: Map<String, Long>,
        dealerSeat: Int,
        activeElapsedMillis: Long,
        config: TournamentConfig,
    ): TournamentState = state.copy(
        accumulatedActiveMillis = activeElapsedMillis,
        appliedLevelIndex = levelIndex(config, activeElapsedMillis),
        preHandStacks = stacks.filterKeys { id -> state.entrants.any { it.playerId == id } },
        handDealerSeat = dealerSeat,
    )

    fun finalEliminations(
        state: TournamentState,
        finalStacks: Map<String, Long>,
        handNumber: Long,
    ): List<TournamentElimination> {
        val already = state.eliminations.mapTo(mutableSetOf()) { it.playerId }
        val busted = state.entrants.filter { entrant ->
            entrant.playerId !in already &&
                (state.preHandStacks[entrant.playerId] ?: 0) > 0 &&
                (finalStacks[entrant.playerId] ?: 0) == 0L
        }
        if (busted.isEmpty()) return state.eliminations
        val seats = state.entrants.map { it.seat }.sorted()
        val dealer = state.handDealerSeat
        fun clockwiseDistance(seat: Int): Int {
            if (dealer == null || dealer !in seats) return seats.indexOf(seat).coerceAtLeast(0)
            val start = seats.indexOf(dealer)
            val index = seats.indexOf(seat)
            return (index - start + seats.size) % seats.size
        }
        // Worse finish first: lower pre-hand stack, then earlier clockwise after dealer.
        val ordered = busted.sortedWith(
            compareBy<TournamentEntrant> { state.preHandStacks[it.playerId] ?: 0 }
                .thenBy { clockwiseDistance(it.seat) }
                .thenBy { it.playerId },
        )
        var nextOrder = (state.eliminations.maxOfOrNull { it.order } ?: -1L) + 1
        return state.eliminations + ordered.map {
            TournamentElimination(it.playerId, handNumber, nextOrder++)
        }
    }

    fun maybeComplete(
        state: TournamentState,
        finalStacks: Map<String, Long>,
        activeElapsedMillis: Long,
        config: TournamentConfig,
        hasPendingRebuy: Boolean,
    ): TournamentState {
        if (state.status != TournamentStatus.RUNNING || rebuysOpen(config, activeElapsedMillis) || hasPendingRebuy) {
            return state.copy(accumulatedActiveMillis = activeElapsedMillis)
        }
        val eliminatedIds = state.eliminations.mapTo(mutableSetOf()) { it.playerId }
        val alive = state.entrants.filter {
            it.playerId !in eliminatedIds && (finalStacks[it.playerId] ?: 0) > 0
        }
        return if (alive.size == 1) state.copy(
            status = TournamentStatus.COMPLETED,
            accumulatedActiveMillis = activeElapsedMillis,
            championPlayerId = alive.single().playerId,
        ) else state.copy(accumulatedActiveMillis = activeElapsedMillis)
    }

    fun standings(state: TournamentState, stacks: Map<String, Long>, rebuyPending: Set<String>): List<TournamentStanding> {
        val entrantCount = state.entrants.size
        val shares = placementShares(entrantCount)
        val eliminatedWorstFirst = state.eliminations.sortedBy { it.order }
        val finalRanks = eliminatedWorstFirst.mapIndexed { index, elimination ->
            elimination.playerId to entrantCount - index
        }.toMap().toMutableMap()
        state.championPlayerId?.let { finalRanks[it] = 1 }
        val active = state.entrants.filter { it.playerId !in finalRanks }
            .sortedWith(compareByDescending<TournamentEntrant> { stacks[it.playerId] ?: 0 }.thenBy { it.seat })
        var nextProvisionalRank = if (state.championPlayerId != null) 2 else 1
        val provisional = active.associate { it.playerId to nextProvisionalRank++ }
        return state.entrants.map { entrant ->
            val rank = finalRanks[entrant.playerId] ?: provisional[entrant.playerId]
            TournamentStanding(
                playerId = entrant.playerId,
                rank = rank,
                chips = stacks[entrant.playerId] ?: 0,
                eliminated = entrant.playerId in finalRanks && entrant.playerId != state.championPlayerId,
                rebuyPending = entrant.playerId in rebuyPending,
                placementSharePercent = rank?.let(shares::get),
            )
        }.sortedWith(compareBy<TournamentStanding> { it.rank ?: Int.MAX_VALUE }.thenBy { it.playerId })
    }

    fun snapshot(
        state: TournamentState,
        config: TournamentConfig,
        activeElapsedMillis: Long,
        clockAsOfEpochMillis: Long,
        timerRunning: Boolean,
        stacks: Map<String, Long>,
        rebuyPending: Set<String>,
    ): TournamentSnapshot {
        val index = state.appliedLevelIndex.coerceIn(config.blindLevels.indices)
        val blind = config.blindLevels[index]
        return TournamentSnapshot(
            presetId = config.presetId,
            status = state.status,
            rosterLocked = state.entrants.isNotEmpty(),
            entrantCount = state.entrants.size,
            activeElapsedMillis = activeElapsedMillis,
            clockAsOfEpochMillis = clockAsOfEpochMillis,
            timerRunning = timerRunning && state.status == TournamentStatus.RUNNING,
            currentLevelIndex = index,
            currentSmallBlind = blind.smallBlind,
            currentBigBlind = blind.bigBlind,
            nextLevelAtActiveMillis = nextLevelAt(config, activeElapsedMillis),
            blindLevelPending = levelIndex(config, activeElapsedMillis) > state.appliedLevelIndex,
            rebuyEndsAtActiveMillis = config.rebuyDurationMillis,
            rebuysOpen = rebuysOpen(config, activeElapsedMillis) && state.status == TournamentStatus.RUNNING,
            rebuyAmount = config.rebuyAmount,
            standings = standings(state, stacks, rebuyPending),
            championPlayerId = state.championPlayerId,
        )
    }
}
