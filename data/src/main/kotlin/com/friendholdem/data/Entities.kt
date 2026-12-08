package com.friendholdem.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(tableName = "rooms", primaryKeys = ["roomId"])
data class RoomEntity(
    val roomId: String,
    val roomEpoch: Long,
    val roomName: String,
    val role: String,
    val hostKeyFingerprint: String,
    val rulesVersion: Int,
    val createdAt: Long,
    val closedAt: Long? = null,
    val lastRevision: Long = 0,
)

@Entity(
    tableName = "hands",
    foreignKeys = [ForeignKey(
        entity = RoomEntity::class,
        parentColumns = ["roomId"],
        childColumns = ["roomId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("roomId"), Index(value = ["roomId", "handNumber"], unique = true)],
)
data class HandEntity(
    @androidx.room.PrimaryKey val handId: String,
    val roomId: String,
    val handNumber: Long,
    val status: String,
    val dealerSeat: Int,
    val startedAt: Long,
    val completedAt: Long? = null,
    val lastSequence: Long = -1,
    val finalEventHash: String? = null,
    val hostSignature: String? = null,
    val engineVersion: Int = 1,
    val encryptedCheckpoint: ByteArray? = null,
)

@Entity(
    tableName = "hand_events",
    primaryKeys = ["handId", "sequence"],
    foreignKeys = [ForeignKey(
        entity = HandEntity::class,
        parentColumns = ["handId"],
        childColumns = ["handId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("handId"), Index(value = ["eventId"], unique = true)],
)
data class HandEventEntity(
    val handId: String,
    val sequence: Long,
    val eventId: String,
    val eventType: String,
    val actorPlayerId: String?,
    val occurredAt: Long,
    val previousHash: String,
    val eventHash: String,
    val payloadNonce: ByteArray,
    val payloadCiphertext: ByteArray,
)

@Entity(tableName = "replay_requests", indices = [Index("roomId"), Index("requesterKeyFingerprint")])
data class ReplayRequestEntity(
    @androidx.room.PrimaryKey val requestId: String,
    val roomId: String,
    val requesterPlayerId: String,
    val requesterKeyFingerprint: String,
    val scopeJson: String,
    val status: String,
    val requestedAt: Long,
    val decidedAt: Long? = null,
    val decisionReason: String? = null,
)

@Entity(tableName = "replay_grants", indices = [Index("roomId"), Index("subjectKeyFingerprint")])
data class ReplayGrantEntity(
    @androidx.room.PrimaryKey val grantId: String,
    val requestId: String,
    val roomId: String,
    val subjectKeyFingerprint: String,
    val scopeJson: String,
    val issuedAt: Long,
    val revokedAt: Long? = null,
    val grantRevision: Long,
    val signedToken: String,
)

@Entity(tableName = "saved_replays", indices = [Index("roomId"), Index("handId")])
data class SavedReplayEntity(
    @androidx.room.PrimaryKey val packageId: String,
    val roomId: String,
    val handId: String,
    val projectionLevel: String,
    val hostKeyFingerprint: String,
    val grantId: String?,
    val manifestJson: String,
    val eventsSha256: String,
    val payloadNonce: ByteArray,
    val payloadCiphertext: ByteArray,
    val savedAt: Long,
    val verificationStatus: String,
)

@Entity(tableName = "processed_commands", primaryKeys = ["roomId", "commandId"], indices = [Index("processedAt")])
data class ProcessedCommandEntity(
    val roomId: String,
    val commandId: String,
    val playerId: String,
    val accepted: Boolean,
    val resultingRevision: Long,
    val resultJson: String,
    val processedAt: Long,
)
