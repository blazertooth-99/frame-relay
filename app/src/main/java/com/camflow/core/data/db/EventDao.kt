package com.camflow.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface EventDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(event: EventFolderEntity): Long

    @Update
    suspend fun update(event: EventFolderEntity)

    @Query("SELECT * FROM event_folders WHERE id = :eventId LIMIT 1")
    suspend fun getById(eventId: Long): EventFolderEntity?

    @Query("SELECT * FROM event_folders ORDER BY createdAtMillis DESC")
    suspend fun getAll(): List<EventFolderEntity>

    @Query("SELECT * FROM event_folders ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<EventFolderEntity>>

    @Query("UPDATE event_folders SET isLocked = :isLocked WHERE id = :eventId")
    suspend fun setLocked(eventId: Long, isLocked: Boolean)

    @Query(
        "UPDATE event_folders SET driveFolderId = :driveFolderId, driveFolderUrl = :driveFolderUrl WHERE id = :eventId",
    )
    suspend fun updateDriveFolder(eventId: Long, driveFolderId: String, driveFolderUrl: String)

    @Query("DELETE FROM event_folders WHERE id = :eventId")
    suspend fun deleteById(eventId: Long): Int

    @Query("SELECT COUNT(*) FROM event_folders WHERE isLocked = 1")
    fun observeLockedEventCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM event_folders WHERE isLocked = 1")
    suspend fun countLockedEvents(): Int
}
