package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AudioQuality
import com.example.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.monochromeDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "monochrome_preferences"
)

data class UserPreferences(
    val audioQuality: AudioQuality = AudioQuality.LOSSLESS,
    val themeMode: ThemeMode = ThemeMode.MONOCHROME_DARK,
    val autoFailover: Boolean = true,
    val showAudioBadges: Boolean = true,
    val recentSearches: List<String> = emptyList()
)

class UserPreferencesRepository(private val context: Context) {
    private object Keys {
        val AUDIO_QUALITY = stringPreferencesKey("audio_quality")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val AUTO_FAILOVER = booleanPreferencesKey("auto_failover")
        val SHOW_AUDIO_BADGES = booleanPreferencesKey("show_audio_badges")
        val RECENT_SEARCHES = stringPreferencesKey("recent_searches")
    }

    val preferencesFlow: Flow<UserPreferences> = context.monochromeDataStore.data.map { prefs ->
        val rawSearches = prefs[Keys.RECENT_SEARCHES].orEmpty()
        UserPreferences(
            audioQuality = AudioQuality.fromApiValue(prefs[Keys.AUDIO_QUALITY]),
            themeMode = ThemeMode.fromName(prefs[Keys.THEME_MODE]),
            autoFailover = prefs[Keys.AUTO_FAILOVER] ?: true,
            showAudioBadges = prefs[Keys.SHOW_AUDIO_BADGES] ?: true,
            recentSearches = rawSearches.split("||").filter { it.isNotBlank() }
        )
    }

    suspend fun setAudioQuality(quality: AudioQuality) {
        context.monochromeDataStore.edit { it[Keys.AUDIO_QUALITY] = quality.apiValue }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.monochromeDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setAutoFailover(enabled: Boolean) {
        context.monochromeDataStore.edit { it[Keys.AUTO_FAILOVER] = enabled }
    }

    suspend fun setShowAudioBadges(enabled: Boolean) {
        context.monochromeDataStore.edit { it[Keys.SHOW_AUDIO_BADGES] = enabled }
    }

    suspend fun addRecentSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        context.monochromeDataStore.edit { prefs ->
            val current = prefs[Keys.RECENT_SEARCHES]
                .orEmpty()
                .split("||")
                .filter { it.isNotBlank() && !it.equals(trimmed, ignoreCase = true) }
            val updated = (listOf(trimmed) + current).take(8)
            prefs[Keys.RECENT_SEARCHES] = updated.joinToString("||")
        }
    }

    suspend fun clearRecentSearches() {
        context.monochromeDataStore.edit { it.remove(Keys.RECENT_SEARCHES) }
    }
}
