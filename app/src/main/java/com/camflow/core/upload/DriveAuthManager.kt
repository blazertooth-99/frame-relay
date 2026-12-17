package com.camflow.core.upload

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCustomCredentialOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface DriveTokenProvider {
    suspend fun getAccessToken(): String?
    suspend fun refreshAccessToken(): String?
    suspend fun isSignedIn(): Boolean
    suspend fun signOut()
}

data class GoogleAccountProfile(
    val email: String,
    val displayName: String? = null,
)

sealed interface DriveAuthState {
    data object SignedOut : DriveAuthState
    data class SignedIn(val profile: GoogleAccountProfile) : DriveAuthState
    data object OfflineMode : DriveAuthState
}

data class DriveTokenGrant(
    val accessToken: String,
    val expiresAtMillis: Long? = null,
    val email: String? = null,
    val displayName: String? = null,
)

/**
 * Manages Google Drive OAuth 2.0 credentials using AndroidX Credential Manager
 * with the restricted `drive.file` scope (non-blocking Offline Tether Mode supported).
 *
 * Always retains `applicationContext` to prevent leaking Activity references.
 */
class DriveAuthManager(
    context: Context,
    private val credentialManager: CredentialManager =
        CredentialManager.create(context.applicationContext ?: context),
    private val tokenExchanger: suspend (idToken: String, scope: String) -> DriveTokenGrant? =
        { _, _ -> null },
    private val tokenRefresher: suspend (accountEmail: String, scope: String) -> DriveTokenGrant? =
        { _, _ -> null },
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) : DriveTokenProvider {

    private val appContext: Context = context.applicationContext ?: context
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val tokenMutex = Mutex()

    @Volatile
    private var activeAccessToken: String? = null

    @Volatile
    private var tokenExpiresAtMillis: Long? = null

    private val _authState = MutableStateFlow(loadInitialAuthState())
    val authState: StateFlow<DriveAuthState> = _authState.asStateFlow()

    /**
     * Launches AndroidX Credential Manager sign-in with restricted `drive.file` scope.
     * Pass an Activity [uiContext] for the system bottom sheet; this manager never retains it.
     */
    suspend fun signInWithCredentialManager(
        uiContext: Context,
        serverClientId: String,
        filterByAuthorizedAccounts: Boolean = false,
    ): Result<GoogleAccountProfile> = try {
        require(serverClientId.isNotBlank()) { "serverClientId must not be blank" }

        val requestData = Bundle().apply {
            putString(KEY_SERVER_CLIENT_ID, serverClientId)
            putBoolean(KEY_FILTER_BY_AUTHORIZED_ACCOUNTS, filterByAuthorizedAccounts)
            putString(KEY_OAUTH_SCOPE, DRIVE_FILE_SCOPE)
        }
        val option = GetCustomCredentialOption(
            type = GOOGLE_ID_TOKEN_CREDENTIAL_TYPE,
            requestData = requestData,
            candidateQueryData = Bundle(requestData),
            isSystemProviderRequired = false,
        )
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()

        val response = credentialManager.getCredential(
            context = uiContext,
            request = request,
        )
        val credential = response.credential
        val data = (credential as? CustomCredential)?.data ?: credential.data

        val rawIdToken = data.getString(KEY_ID_TOKEN)
        val directAccessToken = data.getString(KEY_ACCESS_TOKEN)
        val bundleEmail = data.getString(KEY_ID) ?: data.getString(KEY_EMAIL)
        val bundleDisplayName = data.getString(KEY_DISPLAY_NAME)

        val grant = when {
            !directAccessToken.isNullOrBlank() -> DriveTokenGrant(
                accessToken = directAccessToken,
                email = bundleEmail,
                displayName = bundleDisplayName,
            )
            !rawIdToken.isNullOrBlank() -> tokenExchanger(rawIdToken, DRIVE_FILE_SCOPE)
            else -> null
        }

        val email = grant?.email ?: bundleEmail
            ?: throw IllegalStateException("Google credential did not contain an account email")
        val profile = GoogleAccountProfile(
            email = email,
            displayName = grant?.displayName ?: bundleDisplayName,
        )
        setActiveSession(
            profile = profile,
            accessToken = grant?.accessToken,
            expiresAtMillis = grant?.expiresAtMillis,
        )
        Result.success(profile)
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    /**
     * Updates the active signed-in session (also usable after OAuth consent token exchange).
     */
    suspend fun setActiveSession(
        profile: GoogleAccountProfile,
        accessToken: String?,
        expiresAtMillis: Long? = null,
    ) {
        tokenMutex.withLock {
            activeAccessToken = accessToken?.takeIf { it.isNotBlank() }
            tokenExpiresAtMillis = expiresAtMillis
            persistProfile(profile = profile, offlineMode = false)
            _authState.value = DriveAuthState.SignedIn(profile)
        }
    }

    /**
     * Switches to Offline Tether Mode without requiring Google login (USB capture & WS display stay active).
     */
    suspend fun enterOfflineMode() {
        tokenMutex.withLock {
            activeAccessToken = null
            tokenExpiresAtMillis = null
            persistProfile(profile = null, offlineMode = true)
            _authState.value = DriveAuthState.OfflineMode
        }
    }

    override suspend fun getAccessToken(): String? {
        val current = activeAccessToken
        val expiresAt = tokenExpiresAtMillis
        if (!current.isNullOrBlank() && (expiresAt == null || nowMillis() < expiresAt - EXPIRY_SKEW_MS)) {
            return current
        }
        return refreshAccessToken()
    }

    override suspend fun refreshAccessToken(): String? = tokenMutex.withLock {
        val signedIn = _authState.value as? DriveAuthState.SignedIn ?: return@withLock null
        val previousToken = activeAccessToken
        val grant = try {
            tokenRefresher(signedIn.profile.email, DRIVE_FILE_SCOPE)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

        val refreshed = grant?.accessToken?.takeIf { it.isNotBlank() }
        if (refreshed != null) {
            activeAccessToken = refreshed
            tokenExpiresAtMillis = grant.expiresAtMillis
            return@withLock refreshed
        }

        // Clear stale token when refresh fails so callers observe expired auth cleanly.
        if (previousToken != null) {
            activeAccessToken = null
            tokenExpiresAtMillis = null
        }
        null
    }

    override suspend fun isSignedIn(): Boolean = _authState.value is DriveAuthState.SignedIn

    override suspend fun signOut() {
        tokenMutex.withLock {
            activeAccessToken = null
            tokenExpiresAtMillis = null
            prefs.edit().clear().apply()
            _authState.value = DriveAuthState.SignedOut
        }
        try {
            credentialManager.clearCredentialState(ClearCredentialStateRequest())
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Credential Manager state clear is best-effort after local token eviction.
        }
    }

    private fun loadInitialAuthState(): DriveAuthState {
        if (prefs.getBoolean(PREF_OFFLINE_MODE, false)) {
            return DriveAuthState.OfflineMode
        }
        val email = prefs.getString(PREF_ACCOUNT_EMAIL, null)?.takeIf { it.isNotBlank() }
            ?: return DriveAuthState.SignedOut
        val displayName = prefs.getString(PREF_ACCOUNT_DISPLAY_NAME, null)
        return DriveAuthState.SignedIn(
            GoogleAccountProfile(email = email, displayName = displayName),
        )
    }

    private fun persistProfile(profile: GoogleAccountProfile?, offlineMode: Boolean) {
        prefs.edit().apply {
            putBoolean(PREF_OFFLINE_MODE, offlineMode)
            if (profile != null) {
                putString(PREF_ACCOUNT_EMAIL, profile.email)
                if (profile.displayName != null) {
                    putString(PREF_ACCOUNT_DISPLAY_NAME, profile.displayName)
                } else {
                    remove(PREF_ACCOUNT_DISPLAY_NAME)
                }
            } else {
                remove(PREF_ACCOUNT_EMAIL)
                remove(PREF_ACCOUNT_DISPLAY_NAME)
            }
        }.apply()
    }

    companion object {
        const val DRIVE_FILE_SCOPE: String = "https://www.googleapis.com/auth/drive.file"
        const val GOOGLE_ID_TOKEN_CREDENTIAL_TYPE: String =
            "com.google.android.libraries.identity.googleid.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL"

        private const val PREFS_NAME = "camflow_drive_auth"
        private const val PREF_ACCOUNT_EMAIL = "account_email"
        private const val PREF_ACCOUNT_DISPLAY_NAME = "account_display_name"
        private const val PREF_OFFLINE_MODE = "offline_mode"

        private const val KEY_SERVER_CLIENT_ID =
            "com.google.android.libraries.identity.googleid.BUNDLE_KEY_SERVER_CLIENT_ID"
        private const val KEY_FILTER_BY_AUTHORIZED_ACCOUNTS =
            "com.google.android.libraries.identity.googleid.BUNDLE_KEY_FILTER_BY_AUTHORIZED_ACCOUNTS"
        private const val KEY_OAUTH_SCOPE = "com.camflow.OAUTH_SCOPE"
        private const val KEY_ID_TOKEN =
            "com.google.android.libraries.identity.googleid.BUNDLE_KEY_ID_TOKEN"
        private const val KEY_ID =
            "com.google.android.libraries.identity.googleid.BUNDLE_KEY_ID"
        private const val KEY_DISPLAY_NAME =
            "com.google.android.libraries.identity.googleid.BUNDLE_KEY_DISPLAY_NAME"
        private const val KEY_EMAIL = "email"
        private const val KEY_ACCESS_TOKEN = "access_token"

        private const val EXPIRY_SKEW_MS = 60_000L
    }
}
