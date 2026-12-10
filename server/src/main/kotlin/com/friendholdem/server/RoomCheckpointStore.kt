package com.friendholdem.server

import com.friendholdem.protocol.PlayerParticipationStatus
import com.friendholdem.protocol.RefillRequestState
import com.friendholdem.protocol.RefillRequestView
import com.friendholdem.protocol.RoomConfig
import com.friendholdem.protocol.RoomGameMode
import com.friendholdem.protocol.RoomRunState
import com.friendholdem.protocol.SystemNotice
import com.friendholdem.protocol.TournamentBlindLevel
import com.friendholdem.protocol.TournamentConfig
import com.friendholdem.protocol.TournamentStatus
import com.friendholdem.tournament.TournamentElimination
import com.friendholdem.tournament.TournamentEntrant
import com.friendholdem.tournament.TournamentState
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

data class CheckpointPlayer(
    val id: String,
    val nickname: String,
    val installationId: String,
    val seat: Int,
    val chips: Long,
    val participation: PlayerParticipationStatus,
    val accountId: String? = null,
)

data class RoomCheckpoint(
    val roomId: String,
    val players: List<CheckpointPlayer>,
    val dealerSeat: Int?,
    val handNumber: Long,
    val runState: RoomRunState,
    val autoNextHand: Boolean,
    val config: RoomConfig = RoomConfig(),
    val refillRequests: List<RefillRequestView> = emptyList(),
    val systemNotices: List<SystemNotice> = emptyList(),
    val inviteCode: String? = null,
    val hostPlayerId: String? = null,
    val tournamentState: TournamentState? = null,
)

/** Atomic, inter-hand room persistence. [loadAll] is the directory startup recovery interface. */
class RoomCheckpointStore(private val dataDirectory: Path) {
    init { Files.createDirectories(dataDirectory) }

    fun save(checkpoint: RoomCheckpoint) {
        val target = path(checkpoint.roomId)
        val temporary = Files.createTempFile(dataDirectory, ".room-${safe(checkpoint.roomId)}-", ".tmp")
        try {
            DataOutputStream(Files.newOutputStream(temporary, StandardOpenOption.TRUNCATE_EXISTING)).use { output ->
                output.writeInt(MAGIC)
                output.writeInt(VERSION)
                output.writeUTF(checkpoint.roomId)
                output.writeLong(checkpoint.handNumber)
                output.writeInt(checkpoint.dealerSeat ?: -1)
                output.writeUTF(checkpoint.runState.name)
                output.writeBoolean(checkpoint.autoNextHand)
                output.writeUTF(checkpoint.config.gameMode.name)
                output.writeLong(checkpoint.config.initialStack)
                output.writeLong(checkpoint.config.smallBlind)
                output.writeLong(checkpoint.config.bigBlind)
                output.writeInt(checkpoint.config.maxPlayers)
                output.writeInt(checkpoint.config.rulesVersion)
                if (VERSION >= 4) {
                    val tournament = checkpoint.config.tournament
                    output.writeBoolean(tournament != null)
                    if (tournament != null) {
                        output.writeUTF(tournament.presetId)
                        output.writeLong(tournament.levelDurationMillis)
                        output.writeInt(tournament.blindLevels.size)
                        tournament.blindLevels.forEach { level ->
                            output.writeLong(level.smallBlind); output.writeLong(level.bigBlind)
                        }
                        output.writeLong(tournament.rebuyDurationMillis)
                        output.writeLong(tournament.rebuyAmount)
                    }
                }
                output.writeBoolean(checkpoint.inviteCode != null)
                checkpoint.inviteCode?.let(output::writeUTF)
                output.writeBoolean(checkpoint.hostPlayerId != null)
                checkpoint.hostPlayerId?.let(output::writeUTF)
                output.writeInt(checkpoint.players.size)
                checkpoint.players.sortedBy { it.seat }.forEach { player ->
                    output.writeUTF(player.id)
                    output.writeUTF(player.nickname)
                    output.writeUTF(player.installationId)
                    output.writeInt(player.seat)
                    output.writeLong(player.chips)
                    output.writeUTF(player.participation.name)
                    output.writeBoolean(player.accountId != null)
                    player.accountId?.let(output::writeUTF)
                }
                output.writeInt(checkpoint.refillRequests.size)
                checkpoint.refillRequests.forEach { request ->
                    output.writeUTF(request.requestId)
                    output.writeUTF(request.playerId)
                    output.writeLong(request.amount)
                    output.writeUTF(request.state.name)
                    output.writeLong(request.requestedAtEpochMillis)
                }
                output.writeInt(checkpoint.systemNotices.size)
                checkpoint.systemNotices.forEach { notice ->
                    output.writeUTF(notice.noticeId)
                    output.writeUTF(notice.key)
                    output.writeBoolean(notice.playerId != null)
                    notice.playerId?.let(output::writeUTF)
                    output.writeBoolean(notice.amount != null)
                    notice.amount?.let(output::writeLong)
                    output.writeLong(notice.resultingRevision)
                }
                val tournamentState = checkpoint.tournamentState
                output.writeBoolean(tournamentState != null)
                if (tournamentState != null) {
                    output.writeUTF(tournamentState.status.name)
                    output.writeLong(tournamentState.accumulatedActiveMillis)
                    output.writeInt(tournamentState.appliedLevelIndex)
                    output.writeInt(tournamentState.entrants.size)
                    tournamentState.entrants.forEach { entrant ->
                        output.writeUTF(entrant.playerId); output.writeInt(entrant.seat)
                    }
                    output.writeInt(tournamentState.eliminations.size)
                    tournamentState.eliminations.forEach { elimination ->
                        output.writeUTF(elimination.playerId)
                        output.writeLong(elimination.handNumber)
                        output.writeLong(elimination.order)
                    }
                    output.writeBoolean(tournamentState.championPlayerId != null)
                    tournamentState.championPlayerId?.let(output::writeUTF)
                    output.writeInt(tournamentState.preHandStacks.size)
                    tournamentState.preHandStacks.forEach { (id, stack) -> output.writeUTF(id); output.writeLong(stack) }
                    output.writeInt(tournamentState.handDealerSeat ?: -1)
                }
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    fun load(roomId: String): RoomCheckpoint? = path(roomId).takeIf(Files::isRegularFile)?.let(::read)

    fun loadAll(): List<RoomCheckpoint> = Files.list(dataDirectory).use { paths ->
        paths.filter { Files.isRegularFile(it) && it.fileName.toString().startsWith("room-") && it.fileName.toString().endsWith(".checkpoint") }
            .map(::read)
            .toList()
    }

    private fun read(path: Path): RoomCheckpoint = DataInputStream(Files.newInputStream(path)).use { input ->
        require(input.readInt() == MAGIC) { "Invalid room checkpoint" }
        val version = input.readInt()
        require(version in 1..VERSION) { "Unsupported room checkpoint version" }
        val roomId = input.readUTF()
        val handNumber = input.readLong()
        val dealer = input.readInt().takeIf { it >= 0 }
        val savedRunState = RoomRunState.valueOf(input.readUTF())
        val auto = input.readBoolean()
        val config = if (version >= 2) {
            val gameMode = RoomGameMode.valueOf(input.readUTF())
            val initialStack = input.readLong()
            val smallBlind = input.readLong()
            val bigBlind = input.readLong()
            val maxPlayers = input.readInt()
            val rulesVersion = input.readInt()
            val tournament = if (version >= 4 && input.readBoolean()) {
                TournamentConfig(
                    presetId = input.readUTF(),
                    levelDurationMillis = input.readLong(),
                    blindLevels = List(input.readInt()) { TournamentBlindLevel(input.readLong(), input.readLong()) },
                    rebuyDurationMillis = input.readLong(),
                    rebuyAmount = input.readLong(),
                )
            } else null
            RoomConfig(gameMode, initialStack, smallBlind, bigBlind, maxPlayers, rulesVersion, tournament)
        } else RoomConfig()
        val inviteCode = if (version >= 3 && input.readBoolean()) input.readUTF() else null
        val hostPlayerId = if (version >= 3 && input.readBoolean()) input.readUTF() else null
        val players = List(input.readInt()) {
            CheckpointPlayer(
                input.readUTF(), input.readUTF(), input.readUTF(), input.readInt(), input.readLong(),
                PlayerParticipationStatus.valueOf(input.readUTF()),
                if (version >= 2 && input.readBoolean()) input.readUTF() else null,
            )
        }
        val refillRequests = if (version >= 2) List(input.readInt()) {
            RefillRequestView(
                requestId = input.readUTF(),
                playerId = input.readUTF(),
                amount = input.readLong(),
                state = RefillRequestState.valueOf(input.readUTF()),
                requestedAtEpochMillis = input.readLong(),
            )
        } else emptyList()
        val notices = if (version >= 2) List(input.readInt()) {
            SystemNotice(
                noticeId = input.readUTF(),
                key = input.readUTF(),
                playerId = if (input.readBoolean()) input.readUTF() else null,
                amount = if (input.readBoolean()) input.readLong() else null,
                resultingRevision = input.readLong(),
            )
        } else emptyList()
        val tournamentState = if (version >= 4 && input.readBoolean()) {
            TournamentState(
                status = TournamentStatus.valueOf(input.readUTF()),
                accumulatedActiveMillis = input.readLong(),
                appliedLevelIndex = input.readInt(),
                entrants = List(input.readInt()) { TournamentEntrant(input.readUTF(), input.readInt()) },
                eliminations = List(input.readInt()) {
                    TournamentElimination(input.readUTF(), input.readLong(), input.readLong())
                },
                championPlayerId = if (input.readBoolean()) input.readUTF() else null,
                preHandStacks = buildMap {
                    repeat(input.readInt()) { put(input.readUTF(), input.readLong()) }
                },
                handDealerSeat = input.readInt().takeIf { it >= 0 },
            )
        } else null
        // A recovered authority never resumes play without an explicit host decision.
        RoomCheckpoint(
            roomId, players, dealer, handNumber,
            if (savedRunState == RoomRunState.PAUSED) savedRunState else RoomRunState.PAUSED,
            auto, config, refillRequests, notices, inviteCode, hostPlayerId, tournamentState,
        )
    }

    private fun path(roomId: String) = dataDirectory.resolve("room-${safe(roomId)}.checkpoint")
    private fun safe(roomId: String): String = roomId.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private companion object {
        const val MAGIC = 0x4c48434b
        const val VERSION = 4
    }
}
