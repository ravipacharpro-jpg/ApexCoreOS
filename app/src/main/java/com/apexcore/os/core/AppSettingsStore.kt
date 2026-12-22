package com.apexcore.os.core

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.apexcore.os.ui.theme.AppThemeMode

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

    var themeMode: AppThemeMode
        get() = runCatching {
            AppThemeMode.valueOf(prefs.getString("theme_mode", AppThemeMode.WARM_CREAM.name)!!)
        }.getOrDefault(AppThemeMode.WARM_CREAM)
        set(value) { prefs.edit().putString("theme_mode", value.name).apply() }

    var activeProviderId: String
        get() = prefs.getString("active_provider_id", "opencode") ?: "opencode"
        set(value) { prefs.edit().putString("active_provider_id", value).apply() }

    var activeProviderName: String
        get() = prefs.getString("active_provider_name", "OpenCode Zen (Default Free)") ?: "OpenCode Zen (Default Free)"
        set(value) { prefs.edit().putString("active_provider_name", value).apply() }

    var activeApiBase: String
        get() = prefs.getString("active_api_base", "https://opencode.ai/zen/v1") ?: "https://opencode.ai/zen/v1"
        set(value) { prefs.edit().putString("active_api_base", value.trim()).apply() }

    var activeModelId: String
        get() = prefs.getString("active_model_id", "big-pickle") ?: "big-pickle"
        set(value) { prefs.edit().putString("active_model_id", value.trim()).apply() }

    var enabledAgents: Set<AgentRole>
        get() {
            val raw = prefs.getStringSet("enabled_agents", null) ?: return AgentRole.entries.toSet()
            val parsed = raw.mapNotNull { runCatching { AgentRole.valueOf(it) }.getOrNull() }.toSet()
            return if (parsed.isEmpty()) setOf(AgentRole.OPENCODE) else parsed
        }
        set(value) {
            prefs.edit().putStringSet("enabled_agents", value.map { it.name }.toSet()).apply()
        }

    var adbEnabled: Boolean
        get() = prefs.getBoolean("adb_enabled", false)
        set(value) { prefs.edit().putBoolean("adb_enabled", value).apply() }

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
    }
}
