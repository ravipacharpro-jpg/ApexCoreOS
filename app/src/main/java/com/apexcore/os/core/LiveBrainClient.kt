package com.apexcore.os.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class ChatTurn(val role: String, val text: String)

/**
 * Universal HTTP client supporting:
 * - Built-in Free (Pollinations POST / + GET fallback, zero API key)
 * - Google Gemini
 * - Anthropic Messages API
 * - OpenCode Zen, OpenRouter, Groq, OpenClaw, and 350+ models.dev OpenAI-compatible providers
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
        npmSdk = store.activeNpmSdk,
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
        npmSdk = provider.npmSdk,
        systemPrompt = "Reply with only: OK",
        turns = listOf(ChatTurn("user", "ok"))
    )

    suspend fun askDirect(
        providerId: String,
        apiBase: String,
        apiKey: String,
        modelId: String,
        npmSdk: String = "",
        systemPrompt: String,
        turns: List<ChatTurn>
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = apiBase.trimEnd('/')
            when {
                providerId == "builtin_free" || npmSdk == "pollinations-plain" ->
                    callPollinationsPlain(modelId, systemPrompt, turns)
                providerId == "google" || npmSdk == "@ai-sdk/google" ->
                    callGemini(apiKey, modelId, systemPrompt, turns)
                providerId == "anthropic" || npmSdk == "@ai-sdk/anthropic" ->
                    callAnthropic(cleanBase.ifBlank { "https://api.anthropic.com/v1" }, apiKey, modelId, systemPrompt, turns)
                else -> {
                    val endpoint = when {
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

    private fun callPollinationsPlain(
        model: String,
        systemPrompt: String,
        turns: List<ChatTurn>
    ): String {
        val cleanModel = if (model.isBlank() || model == "openai-fast") "openai" else model
        val messages = JSONArray().put(
            JSONObject().put("role", "system").put("content", systemPrompt)
        )
        for (turn in turns) {
            messages.put(JSONObject().put("role", turn.role).put("content", turn.text))
        }
        val body = JSONObject()
            .put("messages", messages)
            .put("model", cleanModel)

        val conn = (URL("https://text.pollinations.ai/").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 12000
            readTimeout = 35000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", "ApexCoreOS/1.0")
            outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = conn.responseCode
        val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty().trim()
        if (code in 200..299 && raw.isNotEmpty() && !raw.startsWith("<!DOCTYPE", ignoreCase = true)) {
            return raw
        }

        // Fallback to simple GET request if POST hits transient 503
        val lastUser = turns.lastOrNull()?.text.orEmpty()
        val encoded = URLEncoder.encode(lastUser.take(400), "UTF-8").replace("+", "%20")
        val getConn = (URL("https://text.pollinations.ai/$encoded").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 25000
            setRequestProperty("User-Agent", "ApexCoreOS/1.0")
        }
        val getCode = getConn.responseCode
        val getRaw = (if (getCode in 200..299) getConn.inputStream else getConn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty().trim()
        if (getCode in 200..299 && getRaw.isNotEmpty()) return getRaw

        error("Built-in Free service busy (HTTP $code). Retry in a few seconds or add a free Gemini/OpenRouter key.")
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

    private fun callAnthropic(
        apiBase: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        turns: List<ChatTurn>
    ): String {
        if (apiKey.isBlank()) error("API Key required for Anthropic.")
        val endpoint = if (apiBase.endsWith("/messages")) apiBase else "$apiBase/messages"
        val messages = JSONArray()
        for (turn in turns) {
            messages.put(JSONObject().put("role", turn.role).put("content", turn.text))
        }
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 2048)
            .put("system", systemPrompt)
            .put("messages", messages)

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 12000
            readTimeout = 35000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-api-key", apiKey)
            setRequestProperty("anthropic-version", "2023-06-01")
            outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = conn.responseCode
        val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            val msg = runCatching { JSONObject(raw).getJSONObject("error").getString("message") }
                .getOrDefault("Anthropic HTTP $code")
            error(msg)
        }
        val content = JSONObject(raw).getJSONArray("content")
        return content.getJSONObject(0).getString("text").trim()
    }

    private fun callOpenAiCompatible(
        providerId: String,
        endpoint: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        turns: List<ChatTurn>
    ): String {
        val allowsNoKey = providerId == "opencode" ||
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
            setRequestProperty("User-Agent", if (providerId == "opencode") "opencode/1.0" else "ApexCoreOS/1.0")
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
