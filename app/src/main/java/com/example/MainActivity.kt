package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.lifecycle.lifecycleScope
import com.example.data.AiRepository
import com.example.data.QuizzMeRepository
import com.example.data.SettingsRepository
import com.example.data.drive.DriveSyncManager
import com.example.data.local.AppDatabase
import com.example.ui.navigation.QuizzMeApp
import com.example.ui.theme.QuizzMeTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val repository by lazy {
        val db = AppDatabase.getInstance(applicationContext)
        val settingsRepo = SettingsRepository(applicationContext)
        val driveSync = DriveSyncManager(
            appContext = applicationContext,
            lectureDao = db.lectureDao(),
            pastPaperDao = db.pastPaperDao(),
            tombstoneDao = db.syncTombstoneDao(),
            settingsRepository = settingsRepo
        )
        QuizzMeRepository(
            lectureDao = db.lectureDao(),
            pastPaperDao = db.pastPaperDao(),
            trackerTaskDao = db.trackerTaskDao(),
            syncTombstoneDao = db.syncTombstoneDao(),
            settingsRepository = settingsRepo,
            aiRepository = AiRepository(settingsRepo),
            driveSyncManager = driveSync
        )
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()

        lifecycleScope.launch {
            val drive = repository.settingsRepository.getDriveSyncOnce()
            if (drive.isSignedIn && drive.autoSyncOnWifi) {
                repository.driveSyncManager.scheduleWifiAutoSync(triggerImmediate = false)
            }
        }

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            QuizzMeTheme {
                QuizzMeApp(
                    repository = repository,
                    widthSizeClass = windowSizeClass.widthSizeClass
                )
            }
        }
    }
}
