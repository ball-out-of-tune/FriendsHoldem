package com.friendholdem.server

import com.friendholdem.protocol.PlayerParticipationStatus
import com.friendholdem.protocol.RoomRunState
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
)

data class RoomCheckpoint(
    val roomId: String,
    val players: List<CheckpointPlayer>,
    val dealerSeat: Int?,
    val handNumber: Long,
    val runState: RoomRunState,
    val autoNextHand: Boolean,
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
                output.writeInt(checkpoint.players.size)
                checkpoint.players.sortedBy { it.seat }.forEach { player ->
                    output.writeUTF(player.id)
                    output.writeUTF(player.nickname)
                    output.writeUTF(player.installationId)
                    output.writeInt(player.seat)
                    output.writeLong(player.chips)
                    output.writeUTF(player.participation.name)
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
        require(input.readInt() == VERSION) { "Unsupported room checkpoint version" }
        val roomId = input.readUTF()
        val handNumber = input.readLong()
        val dealer = input.readInt().takeIf { it >= 0 }
        val savedRunState = RoomRunState.valueOf(input.readUTF())
        val auto = input.readBoolean()
        val players = List(input.readInt()) {
            CheckpointPlayer(
                input.readUTF(), input.readUTF(), input.readUTF(), input.readInt(), input.readLong(),
                PlayerParticipationStatus.valueOf(input.readUTF()),
            )
        }
        // A recovered authority never resumes play without an explicit host decision.
        RoomCheckpoint(roomId, players, dealer, handNumber, if (savedRunState == RoomRunState.PAUSED) savedRunState else RoomRunState.PAUSED, auto)
    }

    private fun path(roomId: String) = dataDirectory.resolve("room-${safe(roomId)}.checkpoint")
    private fun safe(roomId: String): String = roomId.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private companion object {
        const val MAGIC = 0x4c48434b
        const val VERSION = 1
    }
}
