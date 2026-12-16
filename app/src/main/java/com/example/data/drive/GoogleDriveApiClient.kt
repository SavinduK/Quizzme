package com.example.data.drive

import com.example.model.DriveFolderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

data class DriveFolderIds(
    val rootId: String,
    val notesFolderId: String,
    val pastPapersFolderId: String,
    val questionsFolderId: String
) {
    fun idFor(type: DriveFolderType): String = when (type) {
        DriveFolderType.NOTES -> notesFolderId
        DriveFolderType.PAST_PAPERS -> pastPapersFolderId
        DriveFolderType.QUESTIONS -> questionsFolderId
    }
}

data class DriveFileMeta(
    val id: String,
    val name: String,
    val modifiedTimeMs: Long,
    val appProperties: Map<String, String>
) {
    val quizzmeId: String?
        get() = appProperties["quizzmeId"]

    val quizzmeUpdatedAtMs: Long
        get() = appProperties["quizzmeUpdatedAt"]?.toLongOrNull() ?: modifiedTimeMs

    val displayTitle: String
        get() = appProperties["quizzmeTitle"]?.takeIf { it.isNotBlank() }
            ?: name.removeSuffix(".json")
}

class DriveUnauthorizedException(message: String) : IOException(message)

class GoogleDriveApiClient {

    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val DRIVE_FILES_BASE = "https://www.googleapis.com/drive/v3/files"
        private const val DRIVE_UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3/files"
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val ROOT_FOLDER_NAME = "QuizzMe Sync"
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 45_000
    }

    suspend fun ensureSyncFolders(accessToken: String): DriveFolderIds = withContext(Dispatchers.IO) {
        val rootId = findOrCreateFolder(
            accessToken = accessToken,
            folderName = ROOT_FOLDER_NAME,
            parentId = null,
            roleKey = "ROOT"
        )
        val notesId = findOrCreateFolder(
            accessToken = accessToken,
            folderName = DriveFolderType.NOTES.folderName,
            parentId = rootId,
            roleKey = DriveFolderType.NOTES.entityTypeKey
        )
        val papersId = findOrCreateFolder(
            accessToken = accessToken,
            folderName = DriveFolderType.PAST_PAPERS.folderName,
            parentId = rootId,
            roleKey = DriveFolderType.PAST_PAPERS.entityTypeKey
        )
        val questionsId = findOrCreateFolder(
            accessToken = accessToken,
            folderName = DriveFolderType.QUESTIONS.folderName,
            parentId = rootId,
            roleKey = DriveFolderType.QUESTIONS.entityTypeKey
        )
        DriveFolderIds(
            rootId = rootId,
            notesFolderId = notesId,
            pastPapersFolderId = papersId,
            questionsFolderId = questionsId
        )
    }

    private fun findOrCreateFolder(
        accessToken: String,
        folderName: String,
        parentId: String?,
        roleKey: String
    ): String {
        val parentClause = if (parentId != null) {
            " and '${escapeQuery(parentId)}' in parents"
        } else {
            ""
        }
        val query = "mimeType = '$FOLDER_MIME' and trashed = false$parentClause and " +
            "(appProperties has { key='quizzmeRole' and value='${escapeQuery(roleKey)}' } or name = '${escapeQuery(folderName)}')"

        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val encodedFields = URLEncoder.encode("files(id,name,appProperties)", "UTF-8")
        val url = "$DRIVE_FILES_BASE?q=$encodedQ&spaces=drive&fields=$encodedFields&pageSize=10"
        val responseBody = executeTextRequest(accessToken, url, "GET", null)
        val files = json.parseToJsonElement(responseBody).jsonObject["files"]?.jsonArray
        val existingId = files?.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.content
        if (!existingId.isNullOrBlank()) {
            return existingId
        }

        val metadata = buildJsonObject {
            put("name", folderName)
            put("mimeType", FOLDER_MIME)
            if (parentId != null) {
                put("parents", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(parentId)) })
            }
            put("appProperties", buildJsonObject {
                put("quizzmeRole", roleKey)
            })
        }.toString()

        val createdBody = executeTextRequest(
            accessToken = accessToken,
            urlString = "$DRIVE_FILES_BASE?fields=id",
            method = "POST",
            jsonBody = metadata
        )
        return json.parseToJsonElement(createdBody).jsonObject["id"]?.jsonPrimitive?.content
            ?: throw IOException("Failed to create Google Drive folder '$folderName'.")
    }

    suspend fun listFolderFiles(accessToken: String, folderId: String): List<DriveFileMeta> = withContext(Dispatchers.IO) {
        val results = mutableListOf<DriveFileMeta>()
        var pageToken: String? = null

        do {
            val query = "'${escapeQuery(folderId)}' in parents and trashed = false and mimeType != '$FOLDER_MIME'"
            val encodedQ = URLEncoder.encode(query, "UTF-8")
            val encodedFields = URLEncoder.encode(
                "nextPageToken,files(id,name,modifiedTime,appProperties)",
                "UTF-8"
            )
            val pageParam = pageToken?.let { "&pageToken=${URLEncoder.encode(it, "UTF-8")}" } ?: ""
            val url = "$DRIVE_FILES_BASE?q=$encodedQ&spaces=drive&fields=$encodedFields&pageSize=100$pageParam"

            val body = executeTextRequest(accessToken, url, "GET", null)
            val rootObj = json.parseToJsonElement(body).jsonObject
            val filesArr = rootObj["files"]?.jsonArray.orEmpty()
            filesArr.forEach { elem ->
                val obj = elem.jsonObject
                val id = obj["id"]?.jsonPrimitive?.content ?: return@forEach
                val name = obj["name"]?.jsonPrimitive?.content ?: "item.json"
                val modTime = obj["modifiedTime"]?.jsonPrimitive?.content
                    ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                    ?: 0L
                val props = obj["appProperties"]?.let { parseStringMap(it.jsonObject) }.orEmpty()
                results.add(
                    DriveFileMeta(
                        id = id,
                        name = name,
                        modifiedTimeMs = modTime,
                        appProperties = props
                    )
                )
            }
            pageToken = rootObj["nextPageToken"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        } while (pageToken != null)

        results
    }

    suspend fun downloadFileText(accessToken: String, fileId: String): String = withContext(Dispatchers.IO) {
        val url = "$DRIVE_FILES_BASE/${URLEncoder.encode(fileId, "UTF-8")}?alt=media"
        executeTextRequest(accessToken, url, "GET", null)
    }

    suspend fun upsertJsonFile(
        accessToken: String,
        folderId: String,
        existingFileId: String?,
        fileName: String,
        jsonContent: String,
        appProperties: Map<String, String>
    ): String = withContext(Dispatchers.IO) {
        val boundary = "quizzme_drive_${System.currentTimeMillis()}"
        val metadataObj = buildJsonObject {
            put("name", fileName)
            put("mimeType", "application/json")
            if (existingFileId == null) {
                put("parents", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(folderId)) })
            }
            put("appProperties", buildJsonObject {
                appProperties.forEach { (k, v) -> put(k, v) }
            })
        }.toString()

        val multipartBody = buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(metadataObj).append("\r\n")
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(jsonContent).append("\r\n")
            append("--").append(boundary).append("--\r\n")
        }

        val url = if (existingFileId != null) {
            "$DRIVE_UPLOAD_BASE/${URLEncoder.encode(existingFileId, "UTF-8")}?uploadType=multipart&fields=id"
        } else {
            "$DRIVE_UPLOAD_BASE?uploadType=multipart&fields=id"
        }
        val method = if (existingFileId != null) "PATCH" else "POST"

        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        }
        try {
            conn.outputStream.use { os ->
                os.write(multipartBody.toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            handleErrorStatus(code, text)
            json.parseToJsonElement(text).jsonObject["id"]?.jsonPrimitive?.content
                ?: existingFileId
                ?: throw IOException("Google Drive did not return file ID after upload.")
        } finally {
            conn.disconnect()
        }
    }

    suspend fun deleteFile(accessToken: String, fileId: String) = withContext(Dispatchers.IO) {
        val url = "$DRIVE_FILES_BASE/${URLEncoder.encode(fileId, "UTF-8")}"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        try {
            val code = conn.responseCode
            if (code == 404) return@withContext // Already gone on Drive
            val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            handleErrorStatus(code, err)
        } finally {
            conn.disconnect()
        }
    }

    private fun executeTextRequest(
        accessToken: String,
        urlString: String,
        method: String,
        jsonBody: String?
    ): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $accessToken")
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        }
        return try {
            if (jsonBody != null) {
                conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            handleErrorStatus(code, text)
            text
        } finally {
            conn.disconnect()
        }
    }

    private fun handleErrorStatus(code: Int, body: String) {
        if (code in 200..299) return
        if (code == 401 || code == 403) {
            throw DriveUnauthorizedException("Google Drive authorization expired or missing permissions ($code).")
        }
        throw IOException("Google Drive API error ($code): ${body.take(240)}")
    }

    private fun parseStringMap(obj: JsonObject): Map<String, String> {
        return obj.mapValues { (_, v) -> v.jsonPrimitive.content }
    }

    private fun escapeQuery(value: String): String {
        return value.replace("\\", "\\\\").replace("'", "\\'")
    }
}
