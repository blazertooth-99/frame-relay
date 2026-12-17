package com.camflow.core.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.camflow.core.display.DisplaySyncMode
import com.camflow.core.theme.AppThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class UploadMode {
    AUTO_SOOC,
    AUTO_PRESET,
    MANUAL_QUICK_EDIT,
}

enum class ResizeProfile(val maxEdgePx: Int?, val jpegQuality: Int) {
    ORIGINAL(maxEdgePx = null, jpegQuality = 95),
    FAST_2048(maxEdgePx = 2048, jpegQuality = 85),
    WEB_1200(maxEdgePx = 1200, jpegQuality = 80),
}

enum class DisplayMode {
    LOCAL_WEBSOCKET,
    HDMI_PRESENTATION,
}

enum class WatermarkPosition {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    BOTTOM_CENTER,
}

data class AppSettings(
    val themeMode: AppThemeMode = AppThemeMode.INDOOR_STUDIO,
    val uploadMode: UploadMode = UploadMode.AUTO_SOOC,
    val resizeProfile: ResizeProfile = ResizeProfile.FAST_2048,
    val displayMode: DisplayMode = DisplayMode.LOCAL_WEBSOCKET,
    val watermarkEnabled: Boolean = false,
    val watermarkLogoPath: String? = null,
    val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    val watermarkOpacity: Float = 0.75f,
    val activePresetId: Long? = null,
    val activeEventId: Long? = null,
    val offlineTetherMode: Boolean = false,
    val autoCleanKeepLastN: Int = 50,
    val displayPort: Int = 8080,
    val displaySyncMode: DisplaySyncMode = DisplaySyncMode.AUTO_ALL,
    val watermarkText: String = "",
    val displayAutoStart: Boolean = false,
    val autoPurgeTrash24h: Boolean = true,
)

private val Context.camFlowDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "camflow_settings",
)

class SettingsDataStore(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.camFlowDataStore)

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val UPLOAD_MODE = stringPreferencesKey("upload_mode")
        val RESIZE_PROFILE = stringPreferencesKey("resize_profile")
        val DISPLAY_MODE = stringPreferencesKey("display_mode")
        val WATERMARK_ENABLED = booleanPreferencesKey("watermark_enabled")
        val WATERMARK_LOGO_PATH = stringPreferencesKey("watermark_logo_path")
        val WATERMARK_POSITION = stringPreferencesKey("watermark_position")
        val WATERMARK_OPACITY = floatPreferencesKey("watermark_opacity")
        val ACTIVE_PRESET_ID = longPreferencesKey("active_preset_id")
        val ACTIVE_EVENT_ID = longPreferencesKey("active_event_id")
        val OFFLINE_TETHER_MODE = booleanPreferencesKey("offline_tether_mode")
        val AUTO_CLEAN_KEEP_LAST_N = intPreferencesKey("auto_clean_keep_last_n")
        val DISPLAY_PORT = intPreferencesKey("display_port")
        val DISPLAY_SYNC_MODE = stringPreferencesKey("display_sync_mode")
        val WATERMARK_TEXT = stringPreferencesKey("watermark_text")
        val DISPLAY_AUTO_START = booleanPreferencesKey("display_auto_start")
        val AUTO_PURGE_TRASH_24H = booleanPreferencesKey("auto_purge_trash_24h")
    }

    val settingsFlow: Flow<AppSettings> = dataStore.data.map { prefs ->
        AppSettings(
            themeMode = prefs[Keys.THEME_MODE].toEnumOrDefault(AppThemeMode.INDOOR_STUDIO),
            uploadMode = prefs[Keys.UPLOAD_MODE].toEnumOrDefault(UploadMode.AUTO_SOOC),
            resizeProfile = prefs[Keys.RESIZE_PROFILE].toEnumOrDefault(ResizeProfile.FAST_2048),
            displayMode = prefs[Keys.DISPLAY_MODE].toEnumOrDefault(DisplayMode.LOCAL_WEBSOCKET),
            watermarkEnabled = prefs[Keys.WATERMARK_ENABLED] ?: false,
            watermarkLogoPath = prefs[Keys.WATERMARK_LOGO_PATH],
            watermarkPosition = prefs[Keys.WATERMARK_POSITION].toEnumOrDefault(WatermarkPosition.BOTTOM_RIGHT),
            watermarkOpacity = (prefs[Keys.WATERMARK_OPACITY] ?: 0.75f).coerceIn(0f, 1f),
            activePresetId = prefs[Keys.ACTIVE_PRESET_ID],
            activeEventId = prefs[Keys.ACTIVE_EVENT_ID],
            offlineTetherMode = prefs[Keys.OFFLINE_TETHER_MODE] ?: false,
            autoCleanKeepLastN = (prefs[Keys.AUTO_CLEAN_KEEP_LAST_N] ?: 50).coerceAtLeast(0),
            displayPort = (prefs[Keys.DISPLAY_PORT] ?: 8080).coerceIn(MIN_DISPLAY_PORT, MAX_DISPLAY_PORT),
            displaySyncMode = prefs[Keys.DISPLAY_SYNC_MODE].toEnumOrDefault(DisplaySyncMode.AUTO_ALL),
            watermarkText = prefs[Keys.WATERMARK_TEXT] ?: "",
            displayAutoStart = prefs[Keys.DISPLAY_AUTO_START] ?: false,
            autoPurgeTrash24h = prefs[Keys.AUTO_PURGE_TRASH_24H] ?: true,
        )
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setUploadMode(mode: UploadMode) {
        dataStore.edit { it[Keys.UPLOAD_MODE] = mode.name }
    }

    suspend fun setDisplaySyncMode(mode: DisplaySyncMode) {
        dataStore.edit { it[Keys.DISPLAY_SYNC_MODE] = mode.name }
    }

    suspend fun setResizeProfile(profile: ResizeProfile) {
        dataStore.edit { it[Keys.RESIZE_PROFILE] = profile.name }
    }

    suspend fun setDisplayMode(mode: DisplayMode) {
        dataStore.edit { it[Keys.DISPLAY_MODE] = mode.name }
    }

    suspend fun setWatermarkConfig(
        enabled: Boolean,
        logoPath: String?,
        position: WatermarkPosition,
        opacity: Float,
        text: String = "",
    ) {
        dataStore.edit { prefs ->
            prefs[Keys.WATERMARK_ENABLED] = enabled
            if (logoPath != null) {
                prefs[Keys.WATERMARK_LOGO_PATH] = logoPath
            } else {
                prefs.remove(Keys.WATERMARK_LOGO_PATH)
            }
            prefs[Keys.WATERMARK_POSITION] = position.name
            prefs[Keys.WATERMARK_OPACITY] = opacity.coerceIn(0f, 1f)
            prefs[Keys.WATERMARK_TEXT] = text
        }
    }

    suspend fun setActivePresetId(presetId: Long?) {
        dataStore.edit { prefs ->
            if (presetId != null) {
                prefs[Keys.ACTIVE_PRESET_ID] = presetId
            } else {
                prefs.remove(Keys.ACTIVE_PRESET_ID)
            }
        }
    }

    suspend fun setActiveEventId(eventId: Long?) {
        dataStore.edit { prefs ->
            if (eventId != null) {
                prefs[Keys.ACTIVE_EVENT_ID] = eventId
            } else {
                prefs.remove(Keys.ACTIVE_EVENT_ID)
            }
        }
    }

    suspend fun setOfflineTetherMode(enabled: Boolean) {
        dataStore.edit { it[Keys.OFFLINE_TETHER_MODE] = enabled }
    }

    suspend fun setAutoCleanKeepLastN(keepLastN: Int) {
        dataStore.edit { it[Keys.AUTO_CLEAN_KEEP_LAST_N] = keepLastN.coerceAtLeast(0) }
    }

    suspend fun setDisplayPort(port: Int) {
        dataStore.edit { it[Keys.DISPLAY_PORT] = port.coerceIn(MIN_DISPLAY_PORT, MAX_DISPLAY_PORT) }
    }

    suspend fun setDisplayAutoStart(enabled: Boolean) {
        dataStore.edit { it[Keys.DISPLAY_AUTO_START] = enabled }
    }

    suspend fun setAutoPurgeTrash24h(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_PURGE_TRASH_24H] = enabled }
    }

    private inline fun <reified T : Enum<T>> String?.toEnumOrDefault(default: T): T =
        this?.let { raw -> runCatching { enumValueOf<T>(raw) }.getOrNull() } ?: default

    companion object {
        const val MIN_DISPLAY_PORT: Int = 1024
        const val MAX_DISPLAY_PORT: Int = 65535
    }
}
