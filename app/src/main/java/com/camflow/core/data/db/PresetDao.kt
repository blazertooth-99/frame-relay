package com.camflow.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PresetDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(preset: PresetEntity): Long

    @Query("SELECT * FROM presets WHERE id = :presetId LIMIT 1")
    suspend fun getById(presetId: Long): PresetEntity?

    @Query("SELECT * FROM presets ORDER BY createdAtMillis DESC")
    suspend fun getAll(): List<PresetEntity>

    @Query("SELECT * FROM presets ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<PresetEntity>>

    @Query("DELETE FROM presets WHERE id = :presetId")
    suspend fun deleteById(presetId: Long): Int
}
