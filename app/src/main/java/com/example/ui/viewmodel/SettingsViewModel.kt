package com.example.ui.viewmodel

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.QuizzMeRepository
import com.example.data.drive.DriveAuthOutcome
import com.example.data.drive.GoogleDriveAuthManager
import com.example.data.drive.GoogleUserProfile
import com.example.data.local.SyncTombstoneEntity
import com.example.model.DriveSyncSettings
import com.example.model.GeminiModelOption
import com.example.model.QuestionStyle
import com.example.model.QuizSettings
import com.example.model.RemoteDriveFileItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val geminiApiKey: String = "",
    val selectedModel: GeminiModelOption = GeminiModelOption.GEMINI_2_5_FLASH,
    val questionCount: Int = 5,
    val questionStyle: QuestionStyle = QuestionStyle.MCQ,
    val customPrompt: String = "",
    val isSaving: Boolean = false,
    // Google Drive Sync State
    val driveSync: DriveSyncSettings = DriveSyncSettings(),
    val notesCount: Int = 0,
    val pastPapersCount: Int = 0,
    val questionsCount: Int = 0,
    val pendingTombstones: List<SyncTombstoneEntity> = emptyList(),
    val isSigningIn: Boolean = false,
    val isSyncing: Boolean = false,
    val syncProgressMessage: String? = null,
    val remoteFiles: List<RemoteDriveFileItem> = emptyList(),
    val loadingRemoteFiles: Boolean = false,
    val remoteInventoryError: String? = null,
    val deletingRemoteFileId: String? = null,
    // Alert Dialog
    val alertTitle: String? = null,
    val alertMessage: String? = null,
    val alertIsSuccess: Boolean = true
)

class SettingsViewModel(
    private val repository: QuizzMeRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private var pendingConsentAction: (suspend (String) -> Unit)? = null
    private var pendingSignInProfile: GoogleUserProfile? = null

    init {
        viewModelScope.launch {
            repository.settingsFlow.collect { saved ->
                _uiState.update {
                    it.copy(
                        geminiApiKey = saved.geminiApiKey,
                        selectedModel = saved.selectedModel,
                        questionCount = saved.questionCount,
                        questionStyle = saved.questionStyle,
                        customPrompt = saved.customPrompt
                    )
                }
            }
        }
        viewModelScope.launch {
            repository.driveSyncFlow.collect { drive ->
                _uiState.update { it.copy(driveSync = drive) }
            }
        }
        viewModelScope.launch {
            repository.allLectures.collect { lectures ->
                _uiState.update {
                    it.copy(
                        notesCount = lectures.size,
                        questionsCount = lectures.count { lecture -> !lecture.cachedQuizJson.isNullOrBlank() }
                    )
                }
            }
        }
        viewModelScope.launch {
            repository.allPastPapers.collect { papers ->
                _uiState.update { it.copy(pastPapersCount = papers.size) }
            }
        }
        viewModelScope.launch {
            repository.allTombstones.collect { tombstones ->
                _uiState.update { it.copy(pendingTombstones = tombstones) }
            }
        }
    }

    fun setGeminiApiKey(key: String) {
        _uiState.update { it.copy(geminiApiKey = key) }
    }

    fun setSelectedModel(model: GeminiModelOption) {
        _uiState.update { it.copy(selectedModel = model) }
    }

    fun setQuestionCount(count: Int) {
        _uiState.update { it.copy(questionCount = count) }
    }

    fun setQuestionStyle(style: QuestionStyle) {
        _uiState.update { it.copy(questionStyle = style) }
    }

    fun setCustomPrompt(prompt: String) {
        _uiState.update { it.copy(customPrompt = prompt) }
    }

    fun saveSettings() {
        val current = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            try {
                repository.settingsRepository.saveSettings(
                    QuizSettings(
                        geminiApiKey = current.geminiApiKey,
                        selectedModel = current.selectedModel,
                        questionCount = current.questionCount,
                        questionStyle = current.questionStyle,
                        customPrompt = current.customPrompt
                    )
                )
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        alertTitle = "Success",
                        alertMessage = "AI & quiz configurations saved successfully.",
                        alertIsSuccess = true
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        alertTitle = "Error",
                        alertMessage = e.localizedMessage ?: "Could not save configurations locally.",
                        alertIsSuccess = false
                    )
                }
            }
        }
    }

    fun loginWithGoogle(
        activityContext: Context,
        onNeedConsent: (IntentSender) -> Unit
    ) {
        if (!GoogleDriveAuthManager.hasOAuthClientConfigured()) {
            showError("Google OAuth Client ID is not configured in this build.")
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSigningIn = true) }
            try {
                var signedInProfile: GoogleUserProfile? = null
                try {
                    signedInProfile = GoogleDriveAuthManager.signInWithGoogle(activityContext)
                } catch (cancel: GetCredentialCancellationException) {
                    _uiState.update { it.copy(isSigningIn = false) }
                    return@launch
                } catch (_: Exception) {
                    // Fallback to AuthorizationClient consent flow which also resolves userinfo email/name
                }

                pendingSignInProfile = signedInProfile

                if (signedInProfile != null) {
                    repository.settingsRepository.setDriveAccount(
                        email = signedInProfile.email,
                        name = signedInProfile.displayName,
                        authorized = false
                    )
                }

                when (val outcome = GoogleDriveAuthManager.requestDriveAuthorization(activityContext)) {
                    is DriveAuthOutcome.Authorized -> {
                        completeSignInWithToken(outcome.profile ?: signedInProfile)
                    }
                    is DriveAuthOutcome.NeedsResolution -> {
                        pendingConsentAction = { _ ->
                            val latest = _uiState.value.driveSync
                            val msg = if (!latest.accountEmail.isNullOrBlank()) {
                                "Signed in as ${latest.accountEmail} and connected to Google Drive."
                            } else {
                                "Google Drive connected."
                            }
                            showSuccess("Google Drive Connected", msg)
                        }
                        _uiState.update { it.copy(isSigningIn = false) }
                        onNeedConsent(outcome.pendingIntent.intentSender)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(isSigningIn = false) }
                showError(e.localizedMessage ?: "Could not sign in with Google.")
            }
        }
    }

    fun grantDriveAccess(
        context: Context,
        onNeedConsent: (IntentSender) -> Unit
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isSigningIn = true) }
            try {
                when (val outcome = GoogleDriveAuthManager.requestDriveAuthorization(context)) {
                    is DriveAuthOutcome.Authorized -> {
                        completeSignInWithToken(outcome.profile)
                    }
                    is DriveAuthOutcome.NeedsResolution -> {
                        pendingConsentAction = { _ ->
                            showSuccess(
                                "Drive Access Granted",
                                "QuizzMe can now sync your Generated Notes, Past Papers, and Questions folders."
                            )
                        }
                        _uiState.update { it.copy(isSigningIn = false) }
                        onNeedConsent(outcome.pendingIntent.intentSender)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(isSigningIn = false) }
                showError(e.localizedMessage ?: "Failed to authorize Google Drive.")
            }
        }
    }

    fun handleAuthorizationResult(
        context: Context,
        isOk: Boolean,
        data: Intent?
    ) {
        if (!isOk || data == null) {
            pendingConsentAction = null
            _uiState.update { it.copy(isSigningIn = false, isSyncing = false, syncProgressMessage = null) }
            showError("Google Drive permission was canceled.")
            return
        }

        viewModelScope.launch {
            try {
                val authorized = GoogleDriveAuthManager.handleAuthorizationIntentResult(context, data)
                val profile = authorized.profile ?: pendingSignInProfile
                val existingEmail = _uiState.value.driveSync.accountEmail
                val existingName = _uiState.value.driveSync.accountName
                val finalEmail = profile?.email ?: existingEmail
                val finalName = profile?.displayName ?: existingName

                if (!finalEmail.isNullOrBlank()) {
                    repository.settingsRepository.setDriveAccount(
                        email = finalEmail,
                        name = finalName,
                        authorized = true
                    )
                } else {
                    repository.settingsRepository.setDriveAuthorized(true)
                }
                pendingSignInProfile = null

                if (_uiState.value.driveSync.autoSyncOnWifi) {
                    repository.driveSyncManager.scheduleWifiAutoSync(triggerImmediate = false)
                }

                val nextAction = pendingConsentAction
                pendingConsentAction = null
                if (nextAction != null) {
                    nextAction(authorized.accessToken)
                } else {
                    showSuccess(
                        "Google Drive Connected",
                        finalEmail?.let { "Signed in as $it." } ?: "Google Drive access authorized."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingConsentAction = null
                _uiState.update { it.copy(isSigningIn = false, isSyncing = false, syncProgressMessage = null) }
                showError(e.localizedMessage ?: "Google Drive authorization failed.")
            }
        }
    }

    fun logout(context: Context) {
        viewModelScope.launch {
            pendingConsentAction = null
            pendingSignInProfile = null
            repository.driveSyncManager.cancelWifiAutoSync()
            GoogleDriveAuthManager.signOut(context)
            repository.settingsRepository.setDriveAccount(
                email = null,
                name = null,
                authorized = false
            )
            repository.settingsRepository.updateDriveSyncStatus(
                lastSyncAt = 0L,
                statusMessage = ""
            )
            _uiState.update {
                it.copy(
                    remoteFiles = emptyList(),
                    remoteInventoryError = null,
                    syncProgressMessage = null
                )
            }
            showSuccess("Signed Out", "Google Drive account disconnected and Wi-Fi auto-sync paused.")
        }
    }

    fun syncToDrive(
        context: Context,
        onNeedConsent: (IntentSender) -> Unit
    ) {
        if (!_uiState.value.driveSync.isSignedIn) {
            showError("Sign in with your Google email first to sync with Drive.")
            return
        }
        runWithDriveAccess(
            context = context,
            onNeedConsent = onNeedConsent,
            onPrepare = {
                _uiState.update {
                    it.copy(
                        isSyncing = true,
                        syncProgressMessage = "Syncing Notes, Past Papers & Questions folders..."
                    )
                }
            }
        ) { token ->
            try {
                val report = repository.driveSyncManager.syncAll(token)
                _uiState.update {
                    it.copy(
                        isSyncing = false,
                        syncProgressMessage = null
                    )
                }
                showSuccess("Drive Sync Complete", report.formatSummary())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(isSyncing = false, syncProgressMessage = null) }
                showError(e.localizedMessage ?: "Google Drive sync failed.")
            }
        }
    }

    fun toggleAutoSyncWifi(enabled: Boolean) {
        viewModelScope.launch {
            repository.settingsRepository.setAutoSyncOnWifi(enabled)
            if (enabled && _uiState.value.driveSync.isSignedIn) {
                repository.driveSyncManager.scheduleWifiAutoSync(triggerImmediate = true)
            } else {
                repository.driveSyncManager.cancelWifiAutoSync()
            }
        }
    }

    fun toggleSyncDeletesToDrive(enabled: Boolean) {
        viewModelScope.launch {
            repository.settingsRepository.setSyncDeletesToDrive(enabled)
        }
    }

    fun loadRemoteDriveFiles(
        context: Context,
        onNeedConsent: (IntentSender) -> Unit
    ) {
        if (!_uiState.value.driveSync.isSignedIn) {
            _uiState.update {
                it.copy(
                    loadingRemoteFiles = false,
                    remoteInventoryError = "Sign in with Google to inspect your Drive folders."
                )
            }
            return
        }

        runWithDriveAccess(
            context = context,
            onNeedConsent = onNeedConsent,
            onPrepare = {
                _uiState.update {
                    it.copy(
                        loadingRemoteFiles = true,
                        remoteInventoryError = null
                    )
                }
            }
        ) { token ->
            try {
                val items = repository.driveSyncManager.fetchRemoteInventory(token)
                _uiState.update {
                    it.copy(
                        loadingRemoteFiles = false,
                        remoteFiles = items,
                        remoteInventoryError = null
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        loadingRemoteFiles = false,
                        remoteInventoryError = e.localizedMessage ?: "Failed to load Drive folder contents."
                    )
                }
            }
        }
    }

    fun applyTombstoneNow(
        context: Context,
        tombstone: SyncTombstoneEntity,
        onNeedConsent: (IntentSender) -> Unit
    ) {
        runWithDriveAccess(
            context = context,
            onNeedConsent = onNeedConsent,
            onPrepare = {
                _uiState.update { it.copy(deletingRemoteFileId = tombstone.syncKey) }
            }
        ) { token ->
            try {
                repository.driveSyncManager.applyPendingTombstoneNow(token, tombstone)
                val refreshed = runCatching { repository.driveSyncManager.fetchRemoteInventory(token) }.getOrNull()
                _uiState.update { state ->
                    state.copy(
                        deletingRemoteFileId = null,
                        remoteFiles = refreshed ?: state.remoteFiles
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(deletingRemoteFileId = null) }
                showError(e.localizedMessage ?: "Could not delete ${tombstone.title} from Drive.")
            }
        }
    }

    fun applyAllTombstonesNow(
        context: Context,
        onNeedConsent: (IntentSender) -> Unit
    ) {
        val snapshot = _uiState.value.pendingTombstones
        if (snapshot.isEmpty()) return
        runWithDriveAccess(
            context = context,
            onNeedConsent = onNeedConsent,
            onPrepare = {
                _uiState.update { it.copy(deletingRemoteFileId = "__all__") }
            }
        ) { token ->
            try {
                for (tombstone in snapshot) {
                    repository.driveSyncManager.applyPendingTombstoneNow(token, tombstone)
                }
                val refreshed = runCatching { repository.driveSyncManager.fetchRemoteInventory(token) }.getOrNull()
                _uiState.update { state ->
                    state.copy(
                        deletingRemoteFileId = null,
                        remoteFiles = refreshed ?: state.remoteFiles
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(deletingRemoteFileId = null) }
                showError(e.localizedMessage ?: "Failed to process pending Drive deletions.")
            }
        }
    }

    fun dismissTombstone(syncKey: String) {
        viewModelScope.launch {
            repository.dismissTombstone(syncKey)
        }
    }

    fun clearAllTombstones() {
        viewModelScope.launch {
            repository.clearAllTombstones()
        }
    }

    fun deleteRemoteDriveFile(
        context: Context,
        remoteItem: RemoteDriveFileItem,
        alsoDeleteLocal: Boolean,
        onNeedConsent: (IntentSender) -> Unit
    ) {
        runWithDriveAccess(
            context = context,
            onNeedConsent = onNeedConsent,
            onPrepare = {
                _uiState.update { it.copy(deletingRemoteFileId = remoteItem.fileId) }
            }
        ) { token ->
            try {
                repository.driveSyncManager.deleteFromDrive(
                    accessToken = token,
                    remoteItem = remoteItem,
                    alsoDeleteLocal = alsoDeleteLocal
                )
                _uiState.update { state ->
                    state.copy(
                        deletingRemoteFileId = null,
                        remoteFiles = state.remoteFiles.filterNot { it.fileId == remoteItem.fileId }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(deletingRemoteFileId = null) }
                showError(e.localizedMessage ?: "Failed to delete file from Drive.")
            }
        }
    }

    fun dismissAlert() {
        _uiState.update { it.copy(alertTitle = null, alertMessage = null) }
    }

    private suspend fun completeSignInWithToken(profile: GoogleUserProfile?) {
        val effectiveProfile = profile ?: pendingSignInProfile
        pendingSignInProfile = null
        val existingEmail = _uiState.value.driveSync.accountEmail
        val email = effectiveProfile?.email ?: existingEmail
        val name = effectiveProfile?.displayName ?: _uiState.value.driveSync.accountName
        if (!email.isNullOrBlank()) {
            repository.settingsRepository.setDriveAccount(
                email = email,
                name = name,
                authorized = true
            )
            if (_uiState.value.driveSync.autoSyncOnWifi) {
                repository.driveSyncManager.scheduleWifiAutoSync(triggerImmediate = false)
            }
            _uiState.update { it.copy(isSigningIn = false) }
            showSuccess(
                "Google Drive Connected",
                "Signed in as $email. Your Notes, Past Papers, and Questions folders are ready."
            )
        } else {
            repository.settingsRepository.setDriveAuthorized(true)
            _uiState.update { it.copy(isSigningIn = false) }
            showSuccess("Google Drive Connected", "Google Drive access authorized.")
        }
    }

    private fun runWithDriveAccess(
        context: Context,
        onNeedConsent: (IntentSender) -> Unit,
        onPrepare: () -> Unit,
        action: suspend (String) -> Unit
    ) {
        viewModelScope.launch {
            onPrepare()
            try {
                when (val outcome = GoogleDriveAuthManager.requestDriveAuthorization(context)) {
                    is DriveAuthOutcome.Authorized -> {
                        if (!_uiState.value.driveSync.driveAuthorized) {
                            repository.settingsRepository.setDriveAuthorized(true)
                        }
                        val profile = outcome.profile
                        if (profile != null && _uiState.value.driveSync.accountEmail.isNullOrBlank()) {
                            repository.settingsRepository.setDriveAccount(
                                email = profile.email,
                                name = profile.displayName,
                                authorized = true
                            )
                        }
                        action(outcome.accessToken)
                    }
                    is DriveAuthOutcome.NeedsResolution -> {
                        pendingConsentAction = action
                        _uiState.update {
                            it.copy(
                                isSyncing = false,
                                loadingRemoteFiles = false,
                                deletingRemoteFileId = null,
                                syncProgressMessage = null
                            )
                        }
                        onNeedConsent(outcome.pendingIntent.intentSender)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSyncing = false,
                        loadingRemoteFiles = false,
                        deletingRemoteFileId = null,
                        syncProgressMessage = null
                    )
                }
                showError(e.localizedMessage ?: "Could not verify Google Drive authorization.")
            }
        }
    }

    private fun showSuccess(title: String, message: String) {
        _uiState.update {
            it.copy(
                alertTitle = title,
                alertMessage = message,
                alertIsSuccess = true
            )
        }
    }

    private fun showError(message: String) {
        _uiState.update {
            it.copy(
                alertTitle = "Google Drive",
                alertMessage = message,
                alertIsSuccess = false
            )
        }
    }
}
