package com.apexcore.os.auth

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

enum class GitHubAuthMethod {
    NONE,
    DEVICE_FLOW,
    PERSONAL_TOKEN
}

data class GitHubSession(
    val connected: Boolean,
    val method: GitHubAuthMethod,
    val username: String
)

data class DeviceCodeState(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val intervalSec: Int
)

/**
 * Supports 1-tap GitHub Device Flow (auto-copies code + opens browser)
 * and Personal Access Token (PAT), both verified against api.github.com/user.
 */
class GitHubAuthManager(private val context: Context) {

    companion object {
        // GitHub CLI public OAuth App client_id for Device Flow (no client secret needed).
        private const val DEVICE_CLIENT_ID = "178c6fc778ccc68e1d6a"
    }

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

    suspend fun startDeviceFlow(): Result<DeviceCodeState> = withContext(Dispatchers.IO) {
        runCatching {
            val body = "client_id=${URLEncoder.encode(DEVICE_CLIENT_ID, "UTF-8")}&scope=${URLEncoder.encode("repo workflow read:user", "UTF-8")}"
            val conn = (URL("https://github.com/login/device/code").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10000
                readTimeout = 10000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                outputStream.use { it.write(body.toByteArray()) }
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(text)
            if (json.has("error")) error(json.optString("error_description", json.getString("error")))
            DeviceCodeState(
                deviceCode = json.getString("device_code"),
                userCode = json.getString("user_code"),
                verificationUri = json.optString("verification_uri", "https://github.com/login/device"),
                intervalSec = json.optInt("interval", 5).coerceAtLeast(5)
            )
        }
    }

    fun copyAndOpenBrowser(state: DeviceCodeState) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("GitHub Device Code", state.userCode))
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(state.verificationUri))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    suspend fun pollDeviceToken(state: DeviceCodeState): Result<GitHubSession> = withContext(Dispatchers.IO) {
        runCatching {
            val intervalMs = state.intervalSec * 1000L
            repeat(36) {
                delay(intervalMs)
                val body = "client_id=${URLEncoder.encode(DEVICE_CLIENT_ID, "UTF-8")}" +
                    "&device_code=${URLEncoder.encode(state.deviceCode, "UTF-8")}" +
                    "&grant_type=urn:ietf:params:oauth:grant-type:device_code"
                val conn = (URL("https://github.com/login/oauth/access_token").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 10000
                    readTimeout = 10000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    outputStream.use { it.write(body.toByteArray()) }
                }
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val token = json.optString("access_token", "")
                if (token.isNotBlank()) {
                    val user = fetchUsername(token)
                    saveToken(token, user, GitHubAuthMethod.DEVICE_FLOW)
                    return@runCatching getSession()
                }
                val err = json.optString("error", "")
                if (err != "authorization_pending" && err != "slow_down") {
                    error(json.optString("error_description", err.ifBlank { "Authorization failed" }))
                }
            }
            error("Timed out waiting for browser authorization.")
        }
    }

    suspend fun verifyAndSavePersonalToken(token: String): Result<GitHubSession> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = token.trim()
            if (clean.isEmpty()) error("Token cannot be empty.")
            val user = fetchUsername(clean)
            saveToken(clean, user, GitHubAuthMethod.PERSONAL_TOKEN)
            getSession()
        }
    }

    suspend fun fetchRepos(): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val token = prefs.getString("gh_token", null).orEmpty()
            if (token.isBlank()) error("GitHub not connected.")
            val conn = (URL("https://api.github.com/user/repos?sort=updated&per_page=10").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 10000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            if (conn.responseCode !in 200..299) error("GitHub API ${conn.responseCode}")
            val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
            (0 until arr.length()).map { idx -> arr.getJSONObject(idx).getString("full_name") }
        }
    }

    private fun fetchUsername(token: String): String {
        val conn = (URL("https://api.github.com/user").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 10000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        if (conn.responseCode !in 200..299) {
            error("Invalid GitHub token (HTTP ${conn.responseCode})")
        }
        val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        return "@" + json.getString("login")
    }

    private fun saveToken(token: String, username: String, method: GitHubAuthMethod) {
        prefs.edit()
            .putString("gh_token", token)
            .putString("gh_user", username)
            .putString("gh_method", method.name)
            .apply()
    }

    fun disconnect() {
        prefs.edit().remove("gh_token").remove("gh_user").remove("gh_method").apply()
    }
}
