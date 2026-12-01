package io.voxbunny.chatterbox.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.voxStudioDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vox_studio_prefs",
)

data class StudioPreferences(
    val hfToken: String = "",
    val lastPresetId: String = ModelPresetRegistry.presets.first().id,
    val customRepoId: String = "",
    val studioMasteringEnabled: Boolean = true,
    val selectedLanguage: String = "en",
    val selectedKokoroVoice: String = "af_heart",
)

class PreferencesRepository(private val context: Context) {
    private object Keys {
        val HF_TOKEN = stringPreferencesKey("hf_token")
        val LAST_PRESET_ID = stringPreferencesKey("last_preset_id")
        val CUSTOM_REPO_ID = stringPreferencesKey("custom_repo_id")
        val STUDIO_MASTERING = booleanPreferencesKey("studio_mastering")
        val SELECTED_LANGUAGE = stringPreferencesKey("selected_language")
        val SELECTED_VOICE = stringPreferencesKey("selected_voice")
    }

    val preferencesFlow: Flow<StudioPreferences> = context.voxStudioDataStore.data.map { prefs ->
        StudioPreferences(
            hfToken = prefs[Keys.HF_TOKEN].orEmpty(),
            lastPresetId = prefs[Keys.LAST_PRESET_ID] ?: ModelPresetRegistry.presets.first().id,
            customRepoId = prefs[Keys.CUSTOM_REPO_ID].orEmpty(),
            studioMasteringEnabled = prefs[Keys.STUDIO_MASTERING] ?: true,
            selectedLanguage = prefs[Keys.SELECTED_LANGUAGE] ?: "en",
            selectedKokoroVoice = prefs[Keys.SELECTED_VOICE] ?: "af_heart",
        )
    }

    suspend fun saveHfToken(token: String) {
        context.voxStudioDataStore.edit { it[Keys.HF_TOKEN] = token.trim() }
    }

    suspend fun saveLastPreset(presetId: String) {
        context.voxStudioDataStore.edit { it[Keys.LAST_PRESET_ID] = presetId }
    }

    suspend fun saveCustomRepoId(repoId: String) {
        context.voxStudioDataStore.edit { it[Keys.CUSTOM_REPO_ID] = repoId.trim() }
    }

    suspend fun saveMasteringEnabled(enabled: Boolean) {
        context.voxStudioDataStore.edit { it[Keys.STUDIO_MASTERING] = enabled }
    }

    suspend fun saveLanguage(code: String) {
        context.voxStudioDataStore.edit { it[Keys.SELECTED_LANGUAGE] = code }
    }

    suspend fun saveKokoroVoice(voice: String) {
        context.voxStudioDataStore.edit { it[Keys.SELECTED_VOICE] = voice }
    }
}
