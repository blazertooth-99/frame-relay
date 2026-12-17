package com.camflow.core.data.db

import androidx.room.TypeConverter

class CamFlowTypeConverters {
    @TypeConverter
    fun fromUploadStatus(value: UploadStatus): String = value.name

    @TypeConverter
    fun toUploadStatus(value: String): UploadStatus = UploadStatus.valueOf(value)

    @TypeConverter
    fun fromLocalStorageState(value: LocalStorageState): String = value.name

    @TypeConverter
    fun toLocalStorageState(value: String): LocalStorageState = LocalStorageState.valueOf(value)

    @TypeConverter
    fun fromPresetType(value: PresetType): String = value.name

    @TypeConverter
    fun toPresetType(value: String): PresetType = PresetType.valueOf(value)
}
