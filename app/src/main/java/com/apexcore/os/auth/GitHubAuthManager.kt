package com.apexcore.os.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

enum class GitHubAuthMethod {
    NONE,
    WEB_OAUTH,
    PERSONAL_TOKEN
}

data class GitHubSession(
    val connected: Boolean,
    val method: GitHubAuthMethod,
    val username: String
)

/**
 * Stores GitHub credentials in Android Keystore-backed EncryptedSharedPreferences
 * and supports both Web OAuth ("Authorize App") and Personal Access Token (PAT).
 */
class GitHubAuthManager(private val context: Context) {

    private val prefs by lazy {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "apexcore_secure_prefs",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun getSession(): GitHubSession {
        val token = prefs.getString("gh_token", null).orEmpty()
        val user = prefs.getString("gh_user", "Connected Account").orEmpty()
        val methodName = prefs.getString("gh_method", GitHubAuthMethod.NONE.name)
        val method = runCatching { GitHubAuthMethod.valueOf(methodName ?: "NONE") }
            .getOrDefault(GitHubAuthMethod.NONE)
        return GitHubSession(connected = token.isNotBlank(), method = method, username = user)
    }

    fun buildWebAuthorizeIntent(clientId: String): Intent {
        val uri = Uri.Builder()
            .scheme("https")
            .authority("github.com")
            .appendPath("login")
            .appendPath("oauth")
            .appendPath("authorize")
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("scope", "repo workflow read:user")
            .appendQueryParameter("redirect_uri", "apexcore://oauth/callback")
            .build()
        return Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun savePersonalToken(token: String, username: String = "PAT User"): Boolean {
        val clean = token.trim()
        if (clean.isEmpty()) return false
        prefs.edit()
            .putString("gh_token", clean)
            .putString("gh_user", username.ifBlank { "PAT User" })
            .putString("gh_method", GitHubAuthMethod.PERSONAL_TOKEN.name)
            .apply()
        return true
    }

    fun handleOAuthCallback(uri: Uri): Boolean {
        if (uri.scheme != "apexcore" || uri.host != "oauth") return false
        val code = uri.getQueryParameter("code") ?: return false
        prefs.edit()
            .putString("gh_token", "oauth_code:$code")
            .putString("gh_user", "GitHub OAuth")
            .putString("gh_method", GitHubAuthMethod.WEB_OAUTH.name)
            .apply()
        return true
    }

    fun disconnect() {
        prefs.edit().remove("gh_token").remove("gh_user").remove("gh_method").apply()
    }
}
