package com.apexcore.os.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class ChatTurn(val role: String, val text: String)

/**
 * Universal HTTP client supporting Built-in Free (no key), Gemini, OpenCode Zen,
 * OpenRouter, Groq, OpenClaw, and 350+ models.dev OpenAI-compatible providers.
 */
object LiveBrainClient {

    suspend fun ask(
        store: AppSettingsStore,
        systemPrompt: String,
        turns: List<ChatTurn>
    ): Result<String> = askDirect(
        providerId = store.activeProviderId,
        apiBase = store.activeApiBase,
        apiKey = store.getApiKey(store.activeProviderId),
        modelId = store.activeModelId,
        systemPrompt = systemPrompt,
        turns = turns
    )

    suspend fun testConnection(
        provider: CatalogProvider,
        apiKey: String,
        modelId: String
    ): Result<String> = askDirect(
        providerId = provider.id,
        apiBase = provider.apiBase,
        apiKey = apiKey,
        modelId = modelId,
        systemPrompt = "Reply with only: OK",
        turns = listOf(ChatTurn("user", "ok"))
    )

    suspend fun askDirect(
        providerId: String,
        apiBase: String,
        apiKey: String,
        modelId: String,
        systemPrompt: String,
        turns: List<ChatTurn>
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = apiBase.trimEnd('/')
            when (providerId) {
                "google" -> callGemini(apiKey, modelId, systemPrompt, turns)
                else -> {
                    val endpoint = when {
                        cleanBase.endsWith("/openai") -> cleanBase
                        cleanBase.endsWith("/chat/completions") -> cleanBase
                        else -> "${cleanBase.ifBlank { "https://api.openai.com/v1" }}/chat/completions"
                    }
                    callOpenAiCompatible(
                        providerId = providerId,
                        endpoint = endpoint,
                        apiKey = apiKey,
                        model = modelId,
                        systemPrompt = systemPrompt,
                        turns = turns
                    )
                }
            }
        }
    }

    private fun callGemini(
        apiKey: String,
        model: String,
        systemPrompt: String,
        turns: List<ChatTurn>
    ): String {
        if (apiKey.isBlank()) error("Paste your Google Gemini API Key (AIza...) first.")
        val cleanModel = model.ifBlank { "gemini-2.5-flash" }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent?key=$apiKey"
        val contents = JSONArray()
        for (turn in turns) {
            contents.put(
                JSONObject()
                    .put("role", if (turn.role == "assistant") "model" else "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", turn.text)))
            )
        }
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", contents)

        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 12000
            readTimeout = 35000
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
        providerId: String,
        endpoint: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        turns: List<ChatTurn>
    ): String {
        val allowsNoKey = providerId == "builtin_free" ||
            providerId == "opencode" ||
            providerId == "openclaw" ||
            endpoint.startsWith("http://127.0.0.1") ||
            endpoint.startsWith("http://localhost")
        if (apiKey.isBlank() && !allowsNoKey) {
            error("API Key required for $providerId.")
        }

        val messages = JSONArray().put(
            JSONObject().put("role", "system").put("content", systemPrompt)
        )
        for (turn in turns) {
            messages.put(JSONObject().put("role", turn.role).put("content", turn.text))
        }
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 12000
            readTimeout = 35000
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
