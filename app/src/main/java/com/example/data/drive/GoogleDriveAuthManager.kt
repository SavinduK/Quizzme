package com.example.data.drive

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.util.Base64
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.example.BuildConfig
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class GoogleUserProfile(
    val email: String,
    val displayName: String?
)

sealed interface DriveAuthOutcome {
    data class Authorized(
        val accessToken: String,
        val profile: GoogleUserProfile?
    ) : DriveAuthOutcome

    data class NeedsResolution(
        val pendingIntent: PendingIntent
    ) : DriveAuthOutcome
}

object GoogleDriveAuthManager {
    private const val TAG = "GoogleDriveAuthManager"

    private const val SCOPE_DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
    private const val SCOPE_EMAIL = "https://www.googleapis.com/auth/userinfo.email"
    private const val SCOPE_PROFILE = "https://www.googleapis.com/auth/userinfo.profile"

    private val driveScopes: List<Scope> = listOf(
        Scope(SCOPE_DRIVE_FILE),
        Scope(SCOPE_EMAIL),
        Scope(SCOPE_PROFILE)
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun hasOAuthClientConfigured(): Boolean = BuildConfig.GOOGLE_OAUTH_CLIENT_ID.isNotBlank()

    suspend fun signInWithGoogle(activityContext: Context): GoogleUserProfile {
        val clientId = BuildConfig.GOOGLE_OAUTH_CLIENT_ID
        if (clientId.isBlank()) {
            throw IllegalStateException("Google OAuth Client ID is not configured in this build.")
        }

        val credentialManager = CredentialManager.create(activityContext)
        val option = GetSignInWithGoogleOption.Builder(serverClientId = clientId)
            .setNonce(generateSecureRandomNonce())
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()

        val mutableContext = MutableContextWrapper(activityContext)
        val result = try {
            credentialManager.getCredential(
                context = mutableContext,
                request = request
            )
        } catch (e: GetCredentialCancellationException) {
            throw e
        } catch (e: GetCredentialException) {
            Log.w(TAG, "CredentialManager getCredential failed: ${e.type} - ${e.errorMessage}")
            throw IllegalStateException(
                e.errorMessage?.toString() ?: "Google Sign-In failed. Ensure a Google account is signed in on this device."
            )
        }

        val credential = result.credential
        if (credential is CustomCredential &&
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
            try {
                val googleCred = GoogleIdTokenCredential.createFrom(credential.data)
                return GoogleUserProfile(
                    email = googleCred.id.trim(),
                    displayName = googleCred.displayName?.takeIf { it.isNotBlank() }
                )
            } catch (e: GoogleIdTokenParsingException) {
                throw IllegalStateException("Could not parse Google account credential.", e)
            }
        }
        throw IllegalStateException("Unexpected credential type returned by Google Sign-In.")
    }

    suspend fun requestDriveAuthorization(context: Context): DriveAuthOutcome {
        val request = AuthorizationRequest.Builder()
            .setRequestedScopes(driveScopes)
            .build()

        val authResult = try {
            Identity.getAuthorizationClient(context)
                .authorize(request)
                .awaitResult()
        } catch (e: ApiException) {
            Log.e(TAG, "Drive authorization ApiException code=${e.statusCode}", e)
            throw IllegalStateException(formatPlayServicesAuthError(e))
        }

        if (authResult.hasResolution()) {
            val pending = authResult.pendingIntent
                ?: throw IllegalStateException("Google Drive authorization requires user consent, but no consent prompt was returned.")
            return DriveAuthOutcome.NeedsResolution(pending)
        }

        val token = authResult.accessToken
        if (token.isNullOrBlank()) {
            throw IllegalStateException("Google Drive did not return an access token. Please try granting access again.")
        }

        val profile = fetchUserProfile(token)
        return DriveAuthOutcome.Authorized(accessToken = token, profile = profile)
    }

    suspend fun handleAuthorizationIntentResult(
        context: Context,
        data: Intent?
    ): DriveAuthOutcome.Authorized {
        val authResult: AuthorizationResult = try {
            Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(data)
        } catch (e: ApiException) {
            Log.e(TAG, "Authorization intent failed code=${e.statusCode}", e)
            throw IllegalStateException(formatPlayServicesAuthError(e))
        }

        val token = authResult.accessToken
        if (token.isNullOrBlank()) {
            throw IllegalStateException("Google Drive authorization was canceled or did not grant an access token.")
        }
        val profile = fetchUserProfile(token)
        return DriveAuthOutcome.Authorized(accessToken = token, profile = profile)
    }

    suspend fun getSilentDriveAccessToken(context: Context): String? {
        val request = AuthorizationRequest.Builder()
            .setRequestedScopes(driveScopes)
            .build()

        return try {
            val result = Identity.getAuthorizationClient(context)
                .authorize(request)
                .awaitResult()
            if (result.hasResolution()) {
                null
            } else {
                result.accessToken?.takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Silent Drive token lookup failed: ${e.message}")
            null
        }
    }

    suspend fun fetchUserProfile(accessToken: String): GoogleUserProfile? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL("https://www.googleapis.com/oauth2/v3/userinfo").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("Authorization", "Bearer $accessToken")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) return@runCatching null
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val obj = json.parseToJsonElement(body).jsonObject
                val email = obj["email"]?.jsonPrimitive?.content?.trim().orEmpty()
                val name = obj["name"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() }
                if (email.isBlank()) null else GoogleUserProfile(email = email, displayName = name)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    suspend fun signOut(context: Context) {
        runCatching {
            val credentialManager = CredentialManager.create(context)
            credentialManager.clearCredentialState(ClearCredentialStateRequest())
        }.onFailure {
            Log.w(TAG, "clearCredentialState warning: ${it.message}")
        }
    }

    private fun generateSecureRandomNonce(byteLength: Int = 32): String {
        val randomBytes = ByteArray(byteLength)
        SecureRandom().nextBytes(randomBytes)
        return Base64.encodeToString(randomBytes, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
    }

    private fun formatPlayServicesAuthError(e: ApiException): String {
        return when (e.statusCode) {
            10 -> "OAuth Android client fingerprint is not registered for this app build (DEVELOPER_ERROR 10). Register package com.aistudio.quizzme.rkmxvp and debug SHA-1 in Google Cloud OAuth Clients."
            16 -> "Google Drive sign-in was canceled."
            7 -> "Network unavailable while contacting Google authorization services."
            else -> e.localizedMessage ?: "Google Drive authorization error (code ${e.statusCode})."
        }
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { error ->
            if (cont.isActive) cont.resumeWithException(error)
        }
        addOnCanceledListener {
            cont.cancel()
        }
    }
}
