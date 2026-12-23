package com.apexcore.os.core

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.apexcore.os.ui.theme.AppThemeMode
import org.json.JSONArray
import org.json.JSONObject

class AppSettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("apexcore_ui_prefs", Context.MODE_PRIVATE)

    private val securePrefs by lazy {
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

    init {
        // Migrate broken legacy built-in endpoint/model from earlier installs
        if (activeProviderId == "builtin_free") {
            if (activeApiBase.endsWith("/openai") || activeModelId == "openai-fast") {
                activeApiBase = "https://text.pollinations.ai/"
                activeModelId = "openai"
            }
        }
    }

    var themeMode: AppThemeMode
        get() = runCatching {
            AppThemeMode.valueOf(prefs.getString("theme_mode", AppThemeMode.WARM_CREAM.name)!!)
        }.getOrDefault(AppThemeMode.WARM_CREAM)
        set(value) { prefs.edit().putString("theme_mode", value.name).apply() }

    var activeProviderId: String
        get() = prefs.getString("active_provider_id", "builtin_free") ?: "builtin_free"
        set(value) { prefs.edit().putString("active_provider_id", value).apply() }

    var activeProviderName: String
        get() = prefs.getString("active_provider_name", "Built-in Free (No API Key)") ?: "Built-in Free (No API Key)"
        set(value) { prefs.edit().putString("active_provider_name", value).apply() }

    var activeApiBase: String
        get() = prefs.getString("active_api_base", "https://text.pollinations.ai/")
            ?: "https://text.pollinations.ai/"
        set(value) { prefs.edit().putString("active_api_base", value.trim()).apply() }

    var activeModelId: String
        get() = prefs.getString("active_model_id", "openai") ?: "openai"
        set(value) { prefs.edit().putString("active_model_id", value.trim()).apply() }

    var activeNpmSdk: String
        get() = prefs.getString("active_npm_sdk", "@ai-sdk/openai-compatible") ?: "@ai-sdk/openai-compatible"
        set(value) { prefs.edit().putString("active_npm_sdk", value).apply() }

    var enabledAgents: Set<AgentRole>
        get() {
            val raw = prefs.getStringSet("enabled_agents", null) ?: return AgentRole.entries.toSet()
            val parsed = raw.mapNotNull { runCatching { AgentRole.valueOf(it) }.getOrNull() }.toSet()
            return if (parsed.isEmpty()) setOf(AgentRole.OPENCODE) else parsed
        }
        set(value) {
            prefs.edit().putStringSet("enabled_agents", value.map { it.name }.toSet()).apply()
        }

    var ttsEnabled: Boolean
        get() = prefs.getBoolean("tts_enabled", true)
        set(value) { prefs.edit().putBoolean("tts_enabled", value).apply() }

    var workspacePath: String
        get() = prefs.getString("workspace_path", "/sdcard/ApexProjects") ?: "/sdcard/ApexProjects"
        set(value) { prefs.edit().putString("workspace_path", value.trim()).apply() }

    fun getApiKey(providerId: String): String =
        securePrefs.getString("provider_key_$providerId", "") ?: ""

    fun setApiKey(providerId: String, key: String) {
        securePrefs.edit().putString("provider_key_$providerId", key.trim()).apply()
    }

    fun selectProvider(provider: CatalogProvider, model: CatalogModel) {
        activeProviderId = provider.id
        activeProviderName = provider.name
        activeApiBase = provider.apiBase.ifBlank { "https://api.openai.com/v1" }
        activeModelId = model.id
        activeNpmSdk = provider.npmSdk
    }

    fun saveFeedSnapshot(entries: List<Pair<String, String>>) {
        val arr = JSONArray()
        entries.takeLast(20).forEach { (prompt, reply) ->
            arr.put(JSONObject().put("p", prompt).put("r", reply))
        }
        prefs.edit().putString("chat_history_json", arr.toString()).apply()
    }

    fun loadFeedSnapshot(): List<Pair<String, String>> {
        val raw = prefs.getString("chat_history_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                obj.getString("p") to obj.optString("r", "")
            }
        }.getOrDefault(emptyList())
    }

    fun clearFeedSnapshot() {
        prefs.edit().remove("chat_history_json").apply()
    }
}
