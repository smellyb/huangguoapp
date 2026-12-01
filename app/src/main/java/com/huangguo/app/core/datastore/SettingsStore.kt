package com.huangguo.app.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.huangguo.app.data.model.AppThemeMode
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.QualityPreference
import com.huangguo.app.data.model.ServerLine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.huangguoDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "huangguo_settings_v3"
)

data class AppSettings(
    val apiBaseUrl: String = OfficialCatalogDefaults.DEFAULT_BASE_URL,
    val publishPageUrl: String = OfficialCatalogDefaults.PUBLISH_PAGE_URL,
    val preferredQuality: QualityPreference = QualityPreference.AUTO,
    val preferredSpeed: Float = 1.0f,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val useDynamicColor: Boolean = true,
    val customLines: List<ServerLine> = emptyList(),
    val syncedDirectLines: List<ServerLine> = emptyList(),
    val syncedPermLines: List<ServerLine> = emptyList()
)

class SettingsStore(
    private val context: Context,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
) {
    private object Keys {
        val API_BASE_URL = stringPreferencesKey("api_base_url")
        val PUBLISH_PAGE_URL = stringPreferencesKey("publish_page_url")
        val PREFERRED_QUALITY = stringPreferencesKey("preferred_quality")
        val PREFERRED_SPEED = floatPreferencesKey("preferred_speed")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val USE_DYNAMIC_COLOR = booleanPreferencesKey("use_dynamic_color")
        val CUSTOM_LINES = stringPreferencesKey("custom_lines_json")
        val SYNCED_DIRECT_LINES = stringPreferencesKey("synced_direct_lines_json")
        val SYNCED_PERM_LINES = stringPreferencesKey("synced_perm_lines_json")
    }

    val settingsFlow: Flow<AppSettings> = context.huangguoDataStore.data.map { prefs ->
        AppSettings(
            apiBaseUrl = prefs[Keys.API_BASE_URL]?.ifBlank { null }
                ?: OfficialCatalogDefaults.DEFAULT_BASE_URL,
            publishPageUrl = prefs[Keys.PUBLISH_PAGE_URL]?.ifBlank { null }
                ?: OfficialCatalogDefaults.PUBLISH_PAGE_URL,
            preferredQuality = QualityPreference.fromKey(prefs[Keys.PREFERRED_QUALITY]),
            preferredSpeed = prefs[Keys.PREFERRED_SPEED] ?: 1.0f,
            themeMode = AppThemeMode.fromKey(prefs[Keys.THEME_MODE]),
            useDynamicColor = prefs[Keys.USE_DYNAMIC_COLOR] ?: true,
            customLines = decodeLines(prefs[Keys.CUSTOM_LINES]),
            syncedDirectLines = decodeLines(prefs[Keys.SYNCED_DIRECT_LINES]),
            syncedPermLines = decodeLines(prefs[Keys.SYNCED_PERM_LINES])
        )
    }

    suspend fun setApiBaseUrl(url: String) {
        val clean = url.trim().trimEnd('/').ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        context.huangguoDataStore.edit { it[Keys.API_BASE_URL] = clean }
    }

    suspend fun setPublishPageUrl(url: String) {
        val trimmed = url.trim()
        val normalized = when {
            trimmed.isEmpty() -> OfficialCatalogDefaults.PUBLISH_PAGE_URL
            trimmed.endsWith(".js", ignoreCase = true) -> trimmed
            trimmed.endsWith("/") -> trimmed
            else -> "$trimmed/"
        }
        context.huangguoDataStore.edit { it[Keys.PUBLISH_PAGE_URL] = normalized }
    }

    suspend fun setPreferredQuality(quality: QualityPreference) {
        context.huangguoDataStore.edit { it[Keys.PREFERRED_QUALITY] = quality.key }
    }

    suspend fun setPreferredSpeed(speed: Float) {
        context.huangguoDataStore.edit { it[Keys.PREFERRED_SPEED] = speed }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.huangguoDataStore.edit { it[Keys.THEME_MODE] = mode.key }
    }

    suspend fun setUseDynamicColor(enabled: Boolean) {
        context.huangguoDataStore.edit { it[Keys.USE_DYNAMIC_COLOR] = enabled }
    }

    suspend fun saveCustomLines(lines: List<ServerLine>) {
        context.huangguoDataStore.edit {
            it[Keys.CUSTOM_LINES] = json.encodeToString(ListSerializer(ServerLine.serializer()), lines)
        }
    }

    suspend fun saveSyncedLines(direct: List<ServerLine>, permanent: List<ServerLine>) {
        context.huangguoDataStore.edit {
            it[Keys.SYNCED_DIRECT_LINES] = json.encodeToString(ListSerializer(ServerLine.serializer()), direct)
            it[Keys.SYNCED_PERM_LINES] = json.encodeToString(ListSerializer(ServerLine.serializer()), permanent)
        }
    }

    private fun decodeLines(raw: String?): List<ServerLine> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(ServerLine.serializer()), raw)
        }.getOrDefault(emptyList())
    }
}
