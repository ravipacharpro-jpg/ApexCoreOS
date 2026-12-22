package com.apexcore.os.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Real HTTP client for Gemini, OpenRouter, OpenCode, and OpenClaw Gateway.
 */
object LiveBrainClient {

    suspend fun ask(
        store: AppSettingsStore,
        systemPrompt: String,
        userPrompt: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            when (store.activeProvider) {
                AiProvider.GEMINI -> callGemini(store.geminiApiKey, store.geminiModel, systemPrompt, userPrompt)
                AiProvider.OPENROUTER -> callOpenAiCompatible(
                    endpoint = "https://openrouter.ai/api/v1/chat/completions",
                    apiKey = store.openRouterApiKey,
                    model = store.openRouterModel,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt
                )
                AiProvider.OPENCODE -> callOpenAiCompatible(
                    endpoint = store.openCodeEndpoint,
                    apiKey = store.openCodeApiKey,
                    model = store.openCodeModel,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt
                )
                AiProvider.OPENCLAW -> callOpenAiCompatible(
                    endpoint = store.openClawUrl,
                    apiKey = store.openCodeApiKey,
                    model = "openclaw",
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt
                )
            }
        }
    }

    private fun callGemini(
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String
    ): String {
        if (apiKey.isBlank()) error("Add your Gemini API Key in Settings → AI & API Keys.")
        val cleanModel = model.ifBlank { AiProvider.GEMINI.defaultModel }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent?key=$apiKey"
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
                )
            )

        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 12000
            readTimeout = 30000
            setRequestProperty("Content-Type", "application/json")
            outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = conn.responseCode
        val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            val msg = runCatching { JSONObject(raw).getJSONObject("error").getString("message") }
                .getOrDefault("Gemini HTTP $code")
            error(msg)
        }
        val json = JSONObject(raw)
        val candidates = json.optJSONArray("candidates") ?: error("Empty response from Gemini.")
        val parts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        return parts.getJSONObject(0).getString("text").trim()
    }

    private fun callOpenAiCompatible(
        endpoint: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String
    ): String {
        if (endpoint.isBlank()) error("Set an API endpoint in Settings → AI & API Keys.")
        if (apiKey.isBlank() && !endpoint.startsWith("http://127.0.0.1") && !endpoint.startsWith("http://localhost")) {
            error("Add your API Key in Settings → AI & API Keys.")
        }
        val body = JSONObject()
            .put("model", model)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemPrompt))
                    .put(JSONObject().put("role", "user").put("content", userPrompt))
            )

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 12000
            readTimeout = 30000
            setRequestProperty("Content-Type", "application/json")
            if (apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer $apiKey")
            outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = conn.responseCode
        val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            val msg = runCatching { JSONObject(raw).getJSONObject("error").getString("message") }
                .getOrDefault("Provider HTTP $code")
            error(msg)
        }
        val json = JSONObject(raw)
        val choices = json.optJSONArray("choices") ?: error("No choices returned by provider.")
        return choices.getJSONObject(0).getJSONObject("message").getString("content").trim()
    }
}
