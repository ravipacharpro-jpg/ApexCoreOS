package com.apexcore.os.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class CatalogModel(
    val id: String,
    val name: String,
    val isFree: Boolean,
    val contextLimit: Int
)

data class CatalogProvider(
    val id: String,
    val name: String,
    val apiBase: String,
    val npmSdk: String,
    val docUrl: String,
    val models: List<CatalogModel>
) {
    val hasFreeModel: Boolean get() = models.any { it.isFree }
}

/**
 * Loads the live OpenCode / models.dev provider directory (350+ providers)
 * with built-in defaults for OpenCode Zen, Gemini, OpenRouter, Groq, and OpenClaw.
 */
object ProviderCatalog {

    val builtInProviders: List<CatalogProvider> = listOf(
        CatalogProvider(
            id = "opencode",
            name = "OpenCode Zen (Default Free)",
            apiBase = "https://opencode.ai/zen/v1",
            npmSdk = "@ai-sdk/openai-compatible",
            docUrl = "https://opencode.ai/docs/zen/",
            models = listOf(
                CatalogModel("big-pickle", "Big Pickle (Free)", isFree = true, contextLimit = 200000),
                CatalogModel("gpt-5-nano", "GPT-5 Nano (Free)", isFree = true, contextLimit = 128000),
                CatalogModel("grok-code", "Grok Code Fast (Free)", isFree = true, contextLimit = 128000)
            )
        ),
        CatalogProvider(
            id = "google",
            name = "Google Gemini",
            apiBase = "https://generativelanguage.googleapis.com/v1beta",
            npmSdk = "@ai-sdk/google",
            docUrl = "https://aistudio.google.com/apikey",
            models = listOf(
                CatalogModel("gemini-2.5-flash", "Gemini 2.5 Flash (Free Tier)", isFree = true, contextLimit = 1048576),
                CatalogModel("gemini-2.5-pro", "Gemini 2.5 Pro", isFree = false, contextLimit = 1048576)
            )
        ),
        CatalogProvider(
            id = "openrouter",
            name = "OpenRouter",
            apiBase = "https://openrouter.ai/api/v1",
            npmSdk = "@openrouter/ai-sdk-provider",
            docUrl = "https://openrouter.ai/keys",
            models = listOf(
                CatalogModel("google/gemini-2.0-flash-exp:free", "Gemini 2.0 Flash :free", isFree = true, contextLimit = 1048576),
                CatalogModel("meta-llama/llama-3.3-70b-instruct:free", "Llama 3.3 70B :free", isFree = true, contextLimit = 131072),
                CatalogModel("qwen/qwen-2.5-coder-32b-instruct:free", "Qwen 2.5 Coder 32B :free", isFree = true, contextLimit = 32768)
            )
        ),
        CatalogProvider(
            id = "groq",
            name = "Groq",
            apiBase = "https://api.groq.com/openai/v1",
            npmSdk = "@ai-sdk/groq",
            docUrl = "https://console.groq.com/keys",
            models = listOf(
                CatalogModel("llama-3.3-70b-versatile", "Llama 3.3 70B (Free Tier)", isFree = true, contextLimit = 128000),
                CatalogModel("llama-3.1-8b-instant", "Llama 3.1 8B Instant (Free Tier)", isFree = true, contextLimit = 128000)
            )
        ),
        CatalogProvider(
            id = "openclaw",
            name = "OpenClaw Local Gateway",
            apiBase = "http://127.0.0.1:18789/v1",
            npmSdk = "@ai-sdk/openai-compatible",
            docUrl = "https://docs.openclaw.ai",
            models = listOf(
                CatalogModel("openclaw", "OpenClaw Default", isFree = true, contextLimit = 128000)
            )
        )
    )

    @Volatile
    private var cachedProviders: List<CatalogProvider>? = null

    suspend fun fetchAllProviders(forceRefresh: Boolean = false): Result<List<CatalogProvider>> =
        withContext(Dispatchers.IO) {
            if (!forceRefresh) {
                cachedProviders?.let { return@withContext Result.success(it) }
            }
            runCatching {
                val conn = (URL("https://models.dev/api.json").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 20000
                }
                if (conn.responseCode !in 200..299) error("models.dev HTTP ${conn.responseCode}")
                val raw = conn.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(raw)
                val parsed = mutableListOf<CatalogProvider>()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val pObj = root.optJSONObject(key) ?: continue
                    val id = pObj.optString("id", key)
                    val name = pObj.optString("name", id)
                    val apiBase = pObj.optString("api", "")
                    val npm = pObj.optString("npm", "")
                    val doc = pObj.optString("doc", "")
                    val modelsObj = pObj.optJSONObject("models") ?: continue
                    val models = mutableListOf<CatalogModel>()
                    val mKeys = modelsObj.keys()
                    while (mKeys.hasNext()) {
                        val mKey = mKeys.next()
                        val mObj = modelsObj.optJSONObject(mKey) ?: continue
                        val costObj = mObj.optJSONObject("cost")
                        val inputCost = costObj?.optDouble("input", -1.0) ?: -1.0
                        val isFree = inputCost == 0.0 || mKey.endsWith(":free")
                        val limitObj = mObj.optJSONObject("limit")
                        val ctx = limitObj?.optInt("context", 0) ?: 0
                        models.add(
                            CatalogModel(
                                id = mObj.optString("id", mKey),
                                name = mObj.optString("name", mKey),
                                isFree = isFree,
                                contextLimit = ctx
                            )
                        )
                    }
                    if (models.isNotEmpty()) {
                        models.sortByDescending { it.isFree }
                        parsed.add(CatalogProvider(id, name, apiBase, npm, doc, models))
                    }
                }
                // Merge built-ins at top, followed by all models.dev providers sorted cleanly
                val builtInIds = builtInProviders.map { it.id }.toSet()
                val merged = builtInProviders + parsed
                    .filter { it.id !in builtInIds }
                    .sortedWith(compareByDescending<CatalogProvider> { it.hasFreeModel }.thenBy { it.name })
                cachedProviders = merged
                merged
            }
        }
}
