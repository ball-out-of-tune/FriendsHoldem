package com.friendholdem.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface GameDao {
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertRoom(room: RoomEntity)
    @Upsert suspend fun upsertRoom(room: RoomEntity)
    @Update suspend fun updateRoom(room: RoomEntity)
    @Query("SELECT * FROM rooms WHERE closedAt IS NULL ORDER BY createdAt DESC LIMIT 1") suspend fun activeRoom(): RoomEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertHand(hand: HandEntity)
    @Upsert suspend fun upsertHand(hand: HandEntity)
    @Update suspend fun updateHand(hand: HandEntity)
    @Query("SELECT * FROM hands WHERE roomId = :roomId ORDER BY handNumber DESC") fun observeHands(roomId: String): Flow<List<HandEntity>>
    @Query("SELECT * FROM hands ORDER BY startedAt DESC") fun observeAllHands(): Flow<List<HandEntity>>
    @Query("SELECT * FROM hands WHERE handId = :handId") suspend fun hand(handId: String): HandEntity?
    @Query("SELECT * FROM hands WHERE roomId = :roomId AND handNumber = :handNumber LIMIT 1")
    suspend fun hand(roomId: String, handNumber: Long): HandEntity?
    @Query("SELECT * FROM hands WHERE roomId = :roomId AND encryptedCheckpoint IS NOT NULL ORDER BY handNumber DESC LIMIT 1")
    suspend fun latestCheckpoint(roomId: String): HandEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun appendEvents(events: List<HandEventEntity>)
    @Query("SELECT * FROM hand_events WHERE handId = :handId ORDER BY sequence") suspend fun events(handId: String): List<HandEventEntity>

    @Transaction
    suspend fun appendAndCheckpoint(events: List<HandEventEntity>, updatedHand: HandEntity, updatedRoom: RoomEntity) {
        appendEvents(events)
        updateHand(updatedHand)
        updateRoom(updatedRoom)
    }

    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertReplayRequest(request: ReplayRequestEntity)
    @Update suspend fun updateReplayRequest(request: ReplayRequestEntity)
    @Query("SELECT * FROM replay_requests WHERE roomId = :roomId ORDER BY requestedAt DESC") fun observeReplayRequests(roomId: String): Flow<List<ReplayRequestEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertReplayGrant(grant: ReplayGrantEntity)
    @Update suspend fun updateReplayGrant(grant: ReplayGrantEntity)
    @Query("SELECT * FROM replay_grants WHERE subjectKeyFingerprint = :fingerprint AND revokedAt IS NULL") suspend fun activeGrants(fingerprint: String): List<ReplayGrantEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertSavedReplay(replay: SavedReplayEntity)
    @Query("SELECT * FROM saved_replays ORDER BY savedAt DESC") fun observeSavedReplays(): Flow<List<SavedReplayEntity>>
    @Query("SELECT * FROM saved_replays WHERE packageId = :packageId") suspend fun savedReplay(packageId: String): SavedReplayEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertProcessedCommand(command: ProcessedCommandEntity): Long
    @Query("SELECT * FROM processed_commands WHERE roomId = :roomId AND commandId = :commandId") suspend fun processedCommand(roomId: String, commandId: String): ProcessedCommandEntity?
}
