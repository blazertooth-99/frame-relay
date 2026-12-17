package com.camflow.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Database(
    entities = [
        EventFolderEntity::class,
        PhotoItemEntity::class,
        PresetEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
@TypeConverters(CamFlowTypeConverters::class)
abstract class CamFlowDatabase : RoomDatabase() {
    abstract fun eventDao(): EventDao
    abstract fun photoDao(): PhotoDao
    abstract fun presetDao(): PresetDao

    /**
     * Clears all tables and reclaims SQLite file space via VACUUM.
     * Caller MUST enforce the active-upload guard before invoking.
     */
    suspend fun clearAndVacuum() = withContext(Dispatchers.IO) {
        clearAllTables()
        openHelper.writableDatabase.execSQL("VACUUM")
    }

    companion object {
        const val DATABASE_NAME = "camflow.db"

        @Volatile
        private var instance: CamFlowDatabase? = null

        fun getInstance(context: Context): CamFlowDatabase =
            instance ?: synchronized(this) {
                instance ?: buildDatabase(context.applicationContext).also { instance = it }
            }

        private fun buildDatabase(appContext: Context): CamFlowDatabase =
            Room.databaseBuilder(
                appContext,
                CamFlowDatabase::class.java,
                DATABASE_NAME,
            )
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                // NEVER call fallbackToDestructiveMigration() — explicit Migration(old, new) required.
                .build()
    }
}
