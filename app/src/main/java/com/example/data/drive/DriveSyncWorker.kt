package com.example.data.drive

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.SettingsRepository
import com.example.data.local.AppDatabase

class DriveSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settingsRepo = SettingsRepository(applicationContext)
        val driveSettings = settingsRepo.getDriveSyncOnce()

        if (!driveSettings.isSignedIn || !driveSettings.autoSyncOnWifi) {
            return Result.success()
        }

        val token = GoogleDriveAuthManager.getSilentDriveAccessToken(applicationContext)
        if (token.isNullOrBlank()) {
            settingsRepo.setDriveAuthorized(false)
            settingsRepo.updateDriveSyncStatus(
                lastSyncAt = driveSettings.lastSyncAt,
                statusMessage = "Auto-sync paused: open Settings to re-authorize Google Drive."
            )
            return Result.success()
        }

        val db = AppDatabase.getInstance(applicationContext)
        val syncManager = DriveSyncManager(
            appContext = applicationContext,
            lectureDao = db.lectureDao(),
            pastPaperDao = db.pastPaperDao(),
            tombstoneDao = db.syncTombstoneDao(),
            settingsRepository = settingsRepo
        )

        return try {
            val report = syncManager.syncAll(token)
            settingsRepo.setDriveAuthorized(true)
            Log.d(TAG, "Wi-Fi auto-sync complete: ${report.formatSummary()}")
            Result.success()
        } catch (e: DriveUnauthorizedException) {
            Log.w(TAG, "Wi-Fi auto-sync unauthorized: ${e.message}")
            settingsRepo.setDriveAuthorized(false)
            settingsRepo.updateDriveSyncStatus(
                lastSyncAt = driveSettings.lastSyncAt,
                statusMessage = "Drive access expired. Re-authorize in Settings."
            )
            Result.failure()
        } catch (e: Exception) {
            Log.w(TAG, "Wi-Fi auto-sync transient error, will retry: ${e.message}")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "DriveSyncWorker"
    }
}
