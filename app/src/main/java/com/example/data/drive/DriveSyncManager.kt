package com.example.data.drive

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.data.SettingsRepository
import com.example.data.local.LectureDao
import com.example.data.local.LectureEntity
import com.example.data.local.PastPaperDao
import com.example.data.local.PastPaperEntity
import com.example.data.local.SyncTombstoneDao
import com.example.data.local.SyncTombstoneEntity
import com.example.model.DriveFolderType
import com.example.model.QuizJsonParser
import com.example.model.RemoteDriveFileItem
import com.example.model.SyncedNotePayload
import com.example.model.SyncedPastPaperPayload
import com.example.model.SyncedQuestionsPayload
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

data class DriveSyncReport(
    val notesUploaded: Int = 0,
    val notesDownloaded: Int = 0,
    val pastPapersUploaded: Int = 0,
    val pastPapersDownloaded: Int = 0,
    val questionsUploaded: Int = 0,
    val questionsDownloaded: Int = 0,
    val deletesApplied: Int = 0
) {
    fun formatSummary(): String {
        val uploaded = notesUploaded + pastPapersUploaded + questionsUploaded
        val downloaded = notesDownloaded + pastPapersDownloaded + questionsDownloaded
        return "Synced: $uploaded uploaded, $downloaded downloaded, $deletesApplied deleted"
    }
}

class DriveSyncManager(
    private val appContext: Context,
    private val lectureDao: LectureDao,
    private val pastPaperDao: PastPaperDao,
    private val tombstoneDao: SyncTombstoneDao,
    private val settingsRepository: SettingsRepository,
    private val apiClient: GoogleDriveApiClient = GoogleDriveApiClient()
) {
    companion object {
        private const val PERIODIC_WORK_NAME = "quizzme_drive_wifi_periodic_sync"
        private const val ONE_TIME_WORK_NAME = "quizzme_drive_wifi_one_time_sync"
        private val syncMutex = Mutex()
    }

    suspend fun syncAll(accessToken: String): DriveSyncReport = syncMutex.withLock {
        val syncSettings = settingsRepository.getDriveSyncOnce()
        val folders = apiClient.ensureSyncFolders(accessToken)

        var notesFiles = apiClient.listFolderFiles(accessToken, folders.notesFolderId)
        var papersFiles = apiClient.listFolderFiles(accessToken, folders.pastPapersFolderId)
        var questionsFiles = apiClient.listFolderFiles(accessToken, folders.questionsFolderId)

        var deletesApplied = 0
        val tombstones = tombstoneDao.getAllOnce()
        val activeTombstoneKeys = tombstones.map { it.syncKey }.toMutableSet()

        // 1. Apply pending app deletes to Drive if enabled
        if (syncSettings.syncDeletesToDrive && tombstones.isNotEmpty()) {
            for (tombstone in tombstones) {
                val folderFiles = when (DriveFolderType.fromTypeKey(tombstone.entityType)) {
                    DriveFolderType.NOTES -> notesFiles
                    DriveFolderType.PAST_PAPERS -> papersFiles
                    DriveFolderType.QUESTIONS -> questionsFiles
                }
                val matchingFiles = folderFiles.filter { file ->
                    file.id == tombstone.driveFileId || file.quizzmeId == tombstone.itemId
                }
                matchingFiles.forEach { file ->
                    apiClient.deleteFile(accessToken, file.id)
                    deletesApplied++
                }
                if (matchingFiles.isEmpty() && !tombstone.driveFileId.isNullOrBlank()) {
                    apiClient.deleteFile(accessToken, tombstone.driveFileId)
                    deletesApplied++
                }
                tombstoneDao.deleteByKey(tombstone.syncKey)
                activeTombstoneKeys.remove(tombstone.syncKey)
            }
            // Refresh listings after remote deletions
            notesFiles = apiClient.listFolderFiles(accessToken, folders.notesFolderId)
            papersFiles = apiClient.listFolderFiles(accessToken, folders.pastPapersFolderId)
            questionsFiles = apiClient.listFolderFiles(accessToken, folders.questionsFolderId)
        }

        // 2. Sync Generated Notes Folder
        var notesUp = 0
        var notesDown = 0
        val remoteNotesMap = notesFiles.associateBy { it.quizzmeId ?: it.id }
        val localLectures = lectureDao.getAllOnce()
        val localLectureMap = localLectures.associateBy { it.id }

        for (lecture in localLectures) {
            val remote = remoteNotesMap[lecture.id]
            val remoteTs = remote?.quizzmeUpdatedAtMs ?: 0L
            if (remote == null || lecture.updatedAt > remoteTs + 1000L) {
                val payload = SyncedNotePayload(
                    id = lecture.id,
                    lesson = lecture.lesson,
                    subject = lecture.subject,
                    term = lecture.term,
                    markdownContent = lecture.markdownContent,
                    summaryMarkdown = lecture.summaryMarkdown,
                    updatedAt = lecture.updatedAt
                )
                val body = QuizJsonParser.json.encodeToString(SyncedNotePayload.serializer(), payload)
                apiClient.upsertJsonFile(
                    accessToken = accessToken,
                    folderId = folders.notesFolderId,
                    existingFileId = remote?.id,
                    fileName = buildSafeFileName("${lecture.lesson} (${lecture.subject})", "json"),
                    jsonContent = body,
                    appProperties = mapOf(
                        "quizzmeType" to DriveFolderType.NOTES.entityTypeKey,
                        "quizzmeId" to lecture.id,
                        "quizzmeUpdatedAt" to lecture.updatedAt.toString(),
                        "quizzmeTitle" to lecture.lesson.take(60)
                    )
                )
                notesUp++
            }
        }

        for (remote in notesFiles) {
            val itemId = remote.quizzmeId ?: continue
            if (activeTombstoneKeys.contains("${DriveFolderType.NOTES.entityTypeKey}:$itemId")) continue
            val local = localLectureMap[itemId]
            if (local == null || remote.quizzmeUpdatedAtMs > local.updatedAt + 1000L) {
                val raw = apiClient.downloadFileText(accessToken, remote.id)
                val payload = runCatching {
                    QuizJsonParser.json.decodeFromString(SyncedNotePayload.serializer(), raw)
                }.getOrNull() ?: continue
                val merged = if (local != null) {
                    local.copy(
                        lesson = payload.lesson,
                        subject = payload.subject,
                        term = payload.term,
                        markdownContent = payload.markdownContent,
                        summaryMarkdown = payload.summaryMarkdown ?: local.summaryMarkdown,
                        updatedAt = maxOf(payload.updatedAt, remote.quizzmeUpdatedAtMs)
                    )
                } else {
                    LectureEntity(
                        id = payload.id,
                        lesson = payload.lesson,
                        subject = payload.subject,
                        term = payload.term,
                        markdownContent = payload.markdownContent,
                        summaryMarkdown = payload.summaryMarkdown,
                        updatedAt = maxOf(payload.updatedAt, remote.quizzmeUpdatedAtMs)
                    )
                }
                lectureDao.upsert(merged)
                notesDown++
            }
        }

        // 3. Sync Past Papers Folder
        var papersUp = 0
        var papersDown = 0
        val remotePapersMap = papersFiles.associateBy { it.quizzmeId ?: it.id }
        val localPapers = pastPaperDao.getAllOnce()
        val localPaperMap = localPapers.associateBy { it.id }

        for (paper in localPapers) {
            val remote = remotePapersMap[paper.id]
            val remoteTs = remote?.quizzmeUpdatedAtMs ?: 0L
            if (remote == null || paper.updatedAt > remoteTs + 1000L) {
                val questions = runCatching { QuizJsonParser.parseQuestions(paper.questionsJson) }
                    .getOrDefault(emptyList())
                val payload = SyncedPastPaperPayload(
                    id = paper.id,
                    lesson = paper.lesson,
                    subject = paper.subject,
                    term = paper.term,
                    year = paper.year,
                    linkedLectureId = paper.linkedLectureId,
                    questions = questions,
                    updatedAt = paper.updatedAt
                )
                val body = QuizJsonParser.json.encodeToString(SyncedPastPaperPayload.serializer(), payload)
                val label = listOf(paper.lesson, paper.year).filter { it.isNotBlank() }.joinToString(" ")
                apiClient.upsertJsonFile(
                    accessToken = accessToken,
                    folderId = folders.pastPapersFolderId,
                    existingFileId = remote?.id,
                    fileName = buildSafeFileName(label.ifBlank { paper.subject }, "json"),
                    jsonContent = body,
                    appProperties = mapOf(
                        "quizzmeType" to DriveFolderType.PAST_PAPERS.entityTypeKey,
                        "quizzmeId" to paper.id,
                        "quizzmeUpdatedAt" to paper.updatedAt.toString(),
                        "quizzmeTitle" to label.ifBlank { paper.lesson }.take(60)
                    )
                )
                papersUp++
            }
        }

        for (remote in papersFiles) {
            val itemId = remote.quizzmeId ?: continue
            if (activeTombstoneKeys.contains("${DriveFolderType.PAST_PAPERS.entityTypeKey}:$itemId")) continue
            val local = localPaperMap[itemId]
            if (local == null || remote.quizzmeUpdatedAtMs > local.updatedAt + 1000L) {
                val raw = apiClient.downloadFileText(accessToken, remote.id)
                val payload = runCatching {
                    QuizJsonParser.json.decodeFromString(SyncedPastPaperPayload.serializer(), raw)
                }.getOrNull() ?: continue
                pastPaperDao.upsert(
                    PastPaperEntity(
                        id = payload.id,
                        lesson = payload.lesson,
                        subject = payload.subject,
                        term = payload.term,
                        year = payload.year,
                        linkedLectureId = payload.linkedLectureId,
                        questionsJson = QuizJsonParser.encodeDeck(payload.questions),
                        updatedAt = maxOf(payload.updatedAt, remote.quizzmeUpdatedAtMs)
                    )
                )
                papersDown++
            }
        }

        // 4. Sync Generated Questions Folder
        var questionsUp = 0
        var questionsDown = 0
        val latestLectures = lectureDao.getAllOnce()
        val latestLectureMap = latestLectures.associateBy { it.id }
        val remoteQuestionsMap = questionsFiles.associateBy { it.quizzmeId ?: it.id }

        for (lecture in latestLectures) {
            val rawQuiz = lecture.cachedQuizJson
            if (rawQuiz.isNullOrBlank()) continue
            val effectiveQuizTs = if (lecture.quizUpdatedAt > 0L) lecture.quizUpdatedAt else lecture.updatedAt
            val remote = remoteQuestionsMap[lecture.id]
            val remoteTs = remote?.quizzmeUpdatedAtMs ?: 0L
            if (remote == null || effectiveQuizTs > remoteTs + 1000L) {
                val questions = runCatching { QuizJsonParser.parseQuestions(rawQuiz) }
                    .getOrDefault(emptyList())
                if (questions.isEmpty()) continue
                val payload = SyncedQuestionsPayload(
                    lectureId = lecture.id,
                    lesson = lecture.lesson,
                    subject = lecture.subject,
                    term = lecture.term,
                    cachedQuizStyle = lecture.cachedQuizStyle,
                    questions = questions,
                    quizUpdatedAt = effectiveQuizTs
                )
                val body = QuizJsonParser.json.encodeToString(SyncedQuestionsPayload.serializer(), payload)
                apiClient.upsertJsonFile(
                    accessToken = accessToken,
                    folderId = folders.questionsFolderId,
                    existingFileId = remote?.id,
                    fileName = buildSafeFileName("${lecture.lesson} Questions", "json"),
                    jsonContent = body,
                    appProperties = mapOf(
                        "quizzmeType" to DriveFolderType.QUESTIONS.entityTypeKey,
                        "quizzmeId" to lecture.id,
                        "quizzmeUpdatedAt" to effectiveQuizTs.toString(),
                        "quizzmeTitle" to "${lecture.lesson} (${questions.size} Qs)".take(60)
                    )
                )
                questionsUp++
            }
        }

        for (remote in questionsFiles) {
            val lectureId = remote.quizzmeId ?: continue
            if (activeTombstoneKeys.contains("${DriveFolderType.QUESTIONS.entityTypeKey}:$lectureId")) continue
            if (activeTombstoneKeys.contains("${DriveFolderType.NOTES.entityTypeKey}:$lectureId")) continue
            val local = latestLectureMap[lectureId]
            val localQuizTs = local?.let {
                if (it.quizUpdatedAt > 0L) it.quizUpdatedAt else if (!it.cachedQuizJson.isNullOrBlank()) it.updatedAt else 0L
            } ?: 0L
            if (local == null || local.cachedQuizJson.isNullOrBlank() || remote.quizzmeUpdatedAtMs > localQuizTs + 1000L) {
                val raw = apiClient.downloadFileText(accessToken, remote.id)
                val payload = runCatching {
                    QuizJsonParser.json.decodeFromString(SyncedQuestionsPayload.serializer(), raw)
                }.getOrNull() ?: continue
                if (payload.questions.isEmpty()) continue
                val encoded = QuizJsonParser.encodeDeck(payload.questions)
                val ts = maxOf(payload.quizUpdatedAt, remote.quizzmeUpdatedAtMs)
                if (local != null) {
                    lectureDao.upsert(
                        local.copy(
                            cachedQuizJson = encoded,
                            cachedQuizStyle = payload.cachedQuizStyle ?: local.cachedQuizStyle,
                            quizUpdatedAt = ts
                        )
                    )
                } else {
                    lectureDao.upsert(
                        LectureEntity(
                            id = payload.lectureId,
                            lesson = payload.lesson,
                            subject = payload.subject,
                            term = payload.term,
                            markdownContent = "# ${payload.lesson}\n\nSynced question bank.",
                            cachedQuizJson = encoded,
                            cachedQuizStyle = payload.cachedQuizStyle,
                            quizUpdatedAt = ts,
                            updatedAt = ts
                        )
                    )
                }
                questionsDown++
            }
        }

        val report = DriveSyncReport(
            notesUploaded = notesUp,
            notesDownloaded = notesDown,
            pastPapersUploaded = papersUp,
            pastPapersDownloaded = papersDown,
            questionsUploaded = questionsUp,
            questionsDownloaded = questionsDown,
            deletesApplied = deletesApplied
        )
        settingsRepository.updateDriveSyncStatus(
            lastSyncAt = System.currentTimeMillis(),
            statusMessage = report.formatSummary()
        )
        report
    }

    suspend fun fetchRemoteInventory(accessToken: String): List<RemoteDriveFileItem> {
        val folders = apiClient.ensureSyncFolders(accessToken)
        val notes = apiClient.listFolderFiles(accessToken, folders.notesFolderId).map {
            RemoteDriveFileItem(
                fileId = it.id,
                folderType = DriveFolderType.NOTES,
                itemId = it.quizzmeId ?: it.id,
                fileName = it.name,
                displayTitle = it.displayTitle,
                modifiedAtMs = it.quizzmeUpdatedAtMs
            )
        }
        val papers = apiClient.listFolderFiles(accessToken, folders.pastPapersFolderId).map {
            RemoteDriveFileItem(
                fileId = it.id,
                folderType = DriveFolderType.PAST_PAPERS,
                itemId = it.quizzmeId ?: it.id,
                fileName = it.name,
                displayTitle = it.displayTitle,
                modifiedAtMs = it.quizzmeUpdatedAtMs
            )
        }
        val questions = apiClient.listFolderFiles(accessToken, folders.questionsFolderId).map {
            RemoteDriveFileItem(
                fileId = it.id,
                folderType = DriveFolderType.QUESTIONS,
                itemId = it.quizzmeId ?: it.id,
                fileName = it.name,
                displayTitle = it.displayTitle,
                modifiedAtMs = it.quizzmeUpdatedAtMs
            )
        }
        return (notes + papers + questions).sortedByDescending { it.modifiedAtMs }
    }

    suspend fun deleteFromDrive(
        accessToken: String,
        remoteItem: RemoteDriveFileItem,
        alsoDeleteLocal: Boolean
    ) {
        apiClient.deleteFile(accessToken, remoteItem.fileId)
        val tombstoneKey = "${remoteItem.folderType.entityTypeKey}:${remoteItem.itemId}"
        tombstoneDao.deleteByKey(tombstoneKey)
        if (alsoDeleteLocal) {
            when (remoteItem.folderType) {
                DriveFolderType.NOTES -> {
                    lectureDao.deleteById(remoteItem.itemId)
                }
                DriveFolderType.PAST_PAPERS -> {
                    pastPaperDao.deleteByIdOrAlt(remoteItem.itemId, "paper_${remoteItem.itemId}")
                }
                DriveFolderType.QUESTIONS -> {
                    lectureDao.getById(remoteItem.itemId)?.let { lecture ->
                        lectureDao.upsert(
                            lecture.copy(
                                cachedQuizJson = null,
                                cachedQuizStyle = null,
                                quizUpdatedAt = 0L
                            )
                        )
                    }
                }
            }
        }
    }

    suspend fun applyPendingTombstoneNow(
        accessToken: String,
        tombstone: SyncTombstoneEntity
    ): Boolean {
        val folders = apiClient.ensureSyncFolders(accessToken)
        val folderId = folders.idFor(DriveFolderType.fromTypeKey(tombstone.entityType))
        val files = apiClient.listFolderFiles(accessToken, folderId)
        val matches = files.filter { it.id == tombstone.driveFileId || it.quizzmeId == tombstone.itemId }
        matches.forEach { apiClient.deleteFile(accessToken, it.id) }
        if (matches.isEmpty() && !tombstone.driveFileId.isNullOrBlank()) {
            apiClient.deleteFile(accessToken, tombstone.driveFileId)
        }
        tombstoneDao.deleteByKey(tombstone.syncKey)
        return matches.isNotEmpty()
    }

    fun scheduleWifiAutoSync(triggerImmediate: Boolean = false) {
        val wifiConstraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .build()

        val wm = WorkManager.getInstance(appContext)
        val periodic = PeriodicWorkRequestBuilder<DriveSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(wifiConstraints)
            .build()
        wm.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodic
        )

        if (triggerImmediate) {
            val oneTime = OneTimeWorkRequestBuilder<DriveSyncWorker>()
                .setConstraints(wifiConstraints)
                .build()
            wm.enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                oneTime
            )
        }
    }

    fun cancelWifiAutoSync() {
        val wm = WorkManager.getInstance(appContext)
        wm.cancelUniqueWork(PERIODIC_WORK_NAME)
        wm.cancelUniqueWork(ONE_TIME_WORK_NAME)
    }

    private fun buildSafeFileName(rawTitle: String, ext: String): String {
        val sanitized = rawTitle
            .replace(Regex("[^A-Za-z0-9._\\-() ]"), "_")
            .trim()
            .take(64)
            .ifBlank { "quizzme_item" }
        return "$sanitized.$ext"
    }
}
