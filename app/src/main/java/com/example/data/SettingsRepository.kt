package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.DriveSyncSettings
import com.example.model.GeminiModelOption
import com.example.model.QuestionStyle
import com.example.model.QuizSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "quizzme_prefs")

class SettingsRepository(private val context: Context) {
    private object Keys {
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val GEMINI_MODEL = stringPreferencesKey("gemini_model")
        val QUESTION_COUNT = intPreferencesKey("question_count")
        val QUESTION_STYLE = stringPreferencesKey("question_style")
        val CUSTOM_PROMPT = stringPreferencesKey("custom_prompt")
        val INITIAL_TASKS_SEEDED = booleanPreferencesKey("initial_tasks_seeded")

        // Google Drive Sync Preferences
        val DRIVE_ACCOUNT_EMAIL = stringPreferencesKey("drive_account_email")
        val DRIVE_ACCOUNT_NAME = stringPreferencesKey("drive_account_name")
        val DRIVE_AUTHORIZED = booleanPreferencesKey("drive_authorized")
        val DRIVE_AUTO_SYNC_WIFI = booleanPreferencesKey("drive_auto_sync_wifi")
        val DRIVE_SYNC_DELETES = booleanPreferencesKey("drive_sync_deletes")
        val DRIVE_LAST_SYNC_AT = longPreferencesKey("drive_last_sync_at")
        val DRIVE_LAST_SYNC_STATUS = stringPreferencesKey("drive_last_sync_status")
    }

    val settingsFlow: Flow<QuizSettings> = context.dataStore.data.map { prefs ->
        QuizSettings(
            geminiApiKey = prefs[Keys.GEMINI_API_KEY] ?: "",
            selectedModel = GeminiModelOption.fromIdOrName(prefs[Keys.GEMINI_MODEL]),
            questionCount = prefs[Keys.QUESTION_COUNT] ?: 5,
            questionStyle = QuestionStyle.fromString(prefs[Keys.QUESTION_STYLE]),
            customPrompt = prefs[Keys.CUSTOM_PROMPT] ?: ""
        )
    }

    val driveSyncFlow: Flow<DriveSyncSettings> = context.dataStore.data.map { prefs ->
        DriveSyncSettings(
            accountEmail = prefs[Keys.DRIVE_ACCOUNT_EMAIL]?.takeIf { it.isNotBlank() },
            accountName = prefs[Keys.DRIVE_ACCOUNT_NAME]?.takeIf { it.isNotBlank() },
            driveAuthorized = prefs[Keys.DRIVE_AUTHORIZED] ?: false,
            autoSyncOnWifi = prefs[Keys.DRIVE_AUTO_SYNC_WIFI] ?: false,
            syncDeletesToDrive = prefs[Keys.DRIVE_SYNC_DELETES] ?: true,
            lastSyncAt = prefs[Keys.DRIVE_LAST_SYNC_AT] ?: 0L,
            lastSyncStatus = prefs[Keys.DRIVE_LAST_SYNC_STATUS] ?: ""
        )
    }

    suspend fun getSettingsOnce(): QuizSettings = settingsFlow.first()

    suspend fun getDriveSyncOnce(): DriveSyncSettings = driveSyncFlow.first()

    suspend fun saveSettings(settings: QuizSettings) {
        context.dataStore.edit { prefs ->
            prefs[Keys.GEMINI_API_KEY] = settings.geminiApiKey.trim()
            prefs[Keys.GEMINI_MODEL] = settings.selectedModel.name
            prefs[Keys.QUESTION_COUNT] = settings.questionCount
            prefs[Keys.QUESTION_STYLE] = settings.questionStyle.name
            prefs[Keys.CUSTOM_PROMPT] = settings.customPrompt.trim()
        }
    }

    suspend fun setDriveAccount(email: String?, name: String?, authorized: Boolean) {
        context.dataStore.edit { prefs ->
            if (email.isNullOrBlank()) {
                prefs.remove(Keys.DRIVE_ACCOUNT_EMAIL)
                prefs.remove(Keys.DRIVE_ACCOUNT_NAME)
                prefs[Keys.DRIVE_AUTHORIZED] = false
                prefs[Keys.DRIVE_AUTO_SYNC_WIFI] = false
            } else {
                prefs[Keys.DRIVE_ACCOUNT_EMAIL] = email.trim()
                if (!name.isNullOrBlank()) {
                    prefs[Keys.DRIVE_ACCOUNT_NAME] = name.trim()
                } else {
                    prefs.remove(Keys.DRIVE_ACCOUNT_NAME)
                }
                prefs[Keys.DRIVE_AUTHORIZED] = authorized
            }
        }
    }

    suspend fun setDriveAuthorized(authorized: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DRIVE_AUTHORIZED] = authorized
        }
    }

    suspend fun setAutoSyncOnWifi(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DRIVE_AUTO_SYNC_WIFI] = enabled
        }
    }

    suspend fun setSyncDeletesToDrive(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DRIVE_SYNC_DELETES] = enabled
        }
    }

    suspend fun updateDriveSyncStatus(lastSyncAt: Long, statusMessage: String) {
        context.dataStore.edit { prefs ->
            if (lastSyncAt > 0L) {
                prefs[Keys.DRIVE_LAST_SYNC_AT] = lastSyncAt
            }
            prefs[Keys.DRIVE_LAST_SYNC_STATUS] = statusMessage
        }
    }

    suspend fun isInitialTasksSeeded(): Boolean {
        return context.dataStore.data.map { it[Keys.INITIAL_TASKS_SEEDED] ?: false }.first()
    }

    suspend fun markInitialTasksSeeded() {
        context.dataStore.edit { prefs ->
            prefs[Keys.INITIAL_TASKS_SEEDED] = true
        }
    }
}
