package com.apexcore.os.core

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.apexcore.os.ui.theme.AppThemeMode

enum class AiProvider(val label: String, val defaultModel: String) {
    GEMINI("Gemini (Free Tier)", "gemini-2.5-flash"),
    OPENROUTER("OpenRouter", "google/gemini-2.0-flash-exp:free"),
    OPENCODE("OpenCode / Custom", "opencode/big-pickle"),
    OPENCLAW("OpenClaw Bridge", "openclaw-default")
}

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
            AppThemeMode.valueOf(prefs.getString("theme_mode", AppThemeMode.MINIMAL_LIGHT.name)!!)
        }.getOrDefault(AppThemeMode.MINIMAL_LIGHT)
        set(value) { prefs.edit().putString("theme_mode", value.name).apply() }

    var activeProvider: AiProvider
        get() = runCatching {
            AiProvider.valueOf(prefs.getString("active_provider", AiProvider.GEMINI.name)!!)
        }.getOrDefault(AiProvider.GEMINI)
        set(value) { prefs.edit().putString("active_provider", value.name).apply() }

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

    var geminiModel: String
        get() = prefs.getString("gemini_model", AiProvider.GEMINI.defaultModel) ?: AiProvider.GEMINI.defaultModel
        set(value) { prefs.edit().putString("gemini_model", value.trim()).apply() }

    var openRouterModel: String
        get() = prefs.getString("openrouter_model", AiProvider.OPENROUTER.defaultModel) ?: AiProvider.OPENROUTER.defaultModel
        set(value) { prefs.edit().putString("openrouter_model", value.trim()).apply() }

    var openCodeEndpoint: String
        get() = prefs.getString("opencode_endpoint", "https://api.opencode.ai/v1/chat/completions")
            ?: "https://api.opencode.ai/v1/chat/completions"
        set(value) { prefs.edit().putString("opencode_endpoint", value.trim()).apply() }

    var openCodeModel: String
        get() = prefs.getString("opencode_model", AiProvider.OPENCODE.defaultModel) ?: AiProvider.OPENCODE.defaultModel
        set(value) { prefs.edit().putString("opencode_model", value.trim()).apply() }

    var openClawUrl: String
        get() = prefs.getString("openclaw_url", "http://127.0.0.1:18789/v1/chat/completions")
            ?: "http://127.0.0.1:18789/v1/chat/completions"
        set(value) { prefs.edit().putString("openclaw_url", value.trim()).apply() }

    var geminiApiKey: String
        get() = securePrefs.getString("gemini_api_key", "") ?: ""
        set(value) { securePrefs.edit().putString("gemini_api_key", value.trim()).apply() }

    var openRouterApiKey: String
        get() = securePrefs.getString("openrouter_api_key", "") ?: ""
        set(value) { securePrefs.edit().putString("openrouter_api_key", value.trim()).apply() }

    var openCodeApiKey: String
        get() = securePrefs.getString("opencode_api_key", "") ?: ""
        set(value) { securePrefs.edit().putString("opencode_api_key", value.trim()).apply() }

    fun currentModelName(): String = when (activeProvider) {
        AiProvider.GEMINI -> geminiModel
        AiProvider.OPENROUTER -> openRouterModel
        AiProvider.OPENCODE -> openCodeModel
        AiProvider.OPENCLAW -> "OpenClaw Gateway"
    }
}
