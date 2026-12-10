package com.friendholdem.lan.network

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.friendholdem.data.AppDatabase
import com.friendholdem.data.HandEntity
import com.friendholdem.data.HandEventEntity
import com.friendholdem.data.RoomEntity
import com.friendholdem.protocol.RefillRequestView
import com.friendholdem.protocol.RoomConfig
import com.friendholdem.protocol.SystemNotice
import com.friendholdem.tournament.TournamentState
import com.lanholdem.core.history.HandEventEnvelope
import com.lanholdem.core.history.HistoryJson
import com.lanholdem.core.history.ReplayFrame
import com.lanholdem.core.history.ReplayProjector
import com.lanholdem.core.history.ReplayVisibility
import com.lanholdem.core.rules.EngineState
import com.lanholdem.core.rules.HandPhase
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** Persists the host's private master journal. Payloads are encrypted before Room sees them. */
class AndroidHistoryStore(context: Context) {
    @Serializable
    data class CheckpointPlayer(
        val id: String,
        val nickname: String,
        val isHost: Boolean,
        val seat: Int,
        val chips: Long,
        val participation: String,
        val connected: Boolean,
        val installationId: String? = null,
        val accountId: String? = null,
    )

    @Serializable
    data class Checkpoint(
        val roomId: String,
        val roomName: String,
        val handNumber: Long,
        val dealerSeat: Int?,
        val runState: String,
        val players: List<CheckpointPlayer>,
        val config: RoomConfig = RoomConfig(),
        val refillRequests: List<RefillRequestView> = emptyList(),
        val systemNotices: List<SystemNotice> = emptyList(),
        val tournamentState: TournamentState? = null,
    )

    private val dao = AppDatabase.get(context).gameDao()
    private val key: SecretKey by lazy(::loadOrCreateKey)
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun recordRoom(roomId: String, roomName: String, revision: Long) = withContext(Dispatchers.IO) {
        dao.upsertRoom(
            RoomEntity(
                roomId = roomId,
                roomEpoch = 1,
                roomName = roomName,
                role = "HOST",
                hostKeyFingerprint = InstallationIdentity.fingerprint(),
                rulesVersion = 1,
                createdAt = System.currentTimeMillis(),
                lastRevision = revision,
            ),
        )
    }

    suspend fun append(
        roomId: String,
        roomName: String,
        revision: Long,
        state: EngineState,
        events: List<HandEventEnvelope>,
    ) = withContext(Dispatchers.IO) {
        if (events.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        dao.upsertRoom(
            RoomEntity(roomId, 1, roomName, "HOST", InstallationIdentity.fingerprint(), 1, now, lastRevision = revision),
        )
        val last = events.last()
        dao.upsertHand(
            HandEntity(
                handId = last.handId,
                roomId = roomId,
                handNumber = state.handNumber,
                status = state.phase.name,
                dealerSeat = state.dealerSeat,
                startedAt = events.first().time,
                completedAt = now.takeIf { state.phase == HandPhase.COMPLETE },
                lastSequence = last.sequence,
                finalEventHash = last.eventHash.takeIf { state.phase == HandPhase.COMPLETE },
                engineVersion = 1,
            ),
        )
        dao.appendEvents(events.map(::toEntity))
    }

    fun observeHands(roomId: String): Flow<List<HandEntity>> = dao.observeHands(roomId)
    fun observeAllHands(): Flow<List<HandEntity>> = dao.observeAllHands()

    /** Stores the between-hand host checkpoint in the hand row, encrypted at rest. */
    suspend fun saveCheckpoint(checkpoint: Checkpoint): Boolean = withContext(Dispatchers.IO) {
        var hand: HandEntity? = null
        repeat(5) {
            hand = dao.hand(checkpoint.roomId, checkpoint.handNumber)
            if (hand != null) return@repeat
            delay(25)
        }
        val storedHand = hand ?: return@withContext false
        val plaintext = json.encodeToString(Checkpoint.serializer(), checkpoint).toByteArray(Charsets.UTF_8)
        dao.updateHand(storedHand.copy(encryptedCheckpoint = encrypt(plaintext)))
        true
    }

    /** Returns the newest checkpoint for the last room that was not explicitly closed. */
    suspend fun recoverCheckpoint(): Checkpoint? = withContext(Dispatchers.IO) {
        val room = dao.activeRoom() ?: return@withContext null
        val hand = dao.latestCheckpoint(room.roomId) ?: return@withContext null
        runCatching {
            json.decodeFromString(
                Checkpoint.serializer(),
                decryptBytes(hand.encryptedCheckpoint ?: return@runCatching null).toString(Charsets.UTF_8),
            )
        }.getOrNull()
    }

    suspend fun replayFrames(
        handId: String,
        visibility: ReplayVisibility = ReplayVisibility.FULL,
        viewerPlayerId: String? = null,
    ): List<ReplayFrame> = withContext(Dispatchers.IO) {
        val events = dao.events(handId).map(::decrypt)
        ReplayProjector.project(events, visibility, viewerPlayerId)
    }

    private fun toEntity(event: HandEventEnvelope): HandEventEntity {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val ciphertext = cipher.doFinal(HistoryJson.encode(event).toByteArray(Charsets.UTF_8))
        return HandEventEntity(
            handId = event.handId,
            sequence = event.sequence,
            eventId = event.eventId,
            eventType = event.type.name,
            actorPlayerId = event.actor,
            occurredAt = event.time,
            previousHash = event.previousHash,
            eventHash = event.eventHash,
            payloadNonce = cipher.iv,
            payloadCiphertext = ciphertext,
        )
    }

    fun decrypt(entity: HandEventEntity): HandEventEnvelope {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, entity.payloadNonce))
        return HistoryJson.decode(cipher.doFinal(entity.payloadCiphertext).toString(Charsets.UTF_8))
    }

    private fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val ciphertext = cipher.doFinal(plaintext)
        return byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + ciphertext
    }

    private fun decryptBytes(payload: ByteArray): ByteArray {
        require(payload.isNotEmpty()) { "Empty checkpoint" }
        val nonceSize = payload[0].toInt() and 0xff
        require(nonceSize in 12..16 && payload.size > nonceSize + 1) { "Invalid checkpoint" }
        val nonce = payload.copyOfRange(1, nonceSize + 1)
        val ciphertext = payload.copyOfRange(nonceSize + 1, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
        return cipher.doFinal(ciphertext)
    }

    private fun loadOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object { private const val KEY_ALIAS = "friends_holdem_history_aes" }
}
