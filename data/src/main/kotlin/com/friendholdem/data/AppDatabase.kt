package com.friendholdem.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        RoomEntity::class,
        HandEntity::class,
        HandEventEntity::class,
        ReplayRequestEntity::class,
        ReplayGrantEntity::class,
        SavedReplayEntity::class,
        ProcessedCommandEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun gameDao(): GameDao

    companion object {
        @Volatile private var instance: AppDatabase? = null
        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "friends-holdem.db",
            ).build().also { instance = it }
        }
    }
}
