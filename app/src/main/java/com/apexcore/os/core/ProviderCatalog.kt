package com.apexcore.os.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class CatalogModel(
    val id: String,
    val name: String,
    val isFreeTier: Boolean,
    val contextLimit: Int
)

data class CatalogProvider(
    val id: String,
    val name: String,
    val apiBase: String,
    val npmSdk: String,
    val docUrl: String,
    val noKeyRequired: Boolean,
    val keyHint: String,
    val models: List<CatalogModel>
) {
    val hasFreeTier: Boolean get() = noKeyRequired || models.any { it.isFreeTier }
}

/**
 * Separates true Built-in Free (No-Key) providers from Free-Tier (API Key Required)
 * and the 350+ models.dev provider directory.
 */
object ProviderCatalog {

    val builtInProviders: List<CatalogProvider> = listOf(
        CatalogProvider(
            id = "builtin_free",
            name = "Built-in Free (No API Key)",
            apiBase = "https://text.pollinations.ai/openai",
            npmSdk = "@ai-sdk/openai-compatible",
            docUrl = "",
            noKeyRequired = true,
            keyHint = "",
            models = listOf(
                CatalogModel("openai-fast", "GPT-6 Luna Instant (No Key)", isFreeTier = true, contextLimit = 128000),
                CatalogModel("openai", "GPT-6 Luna Fast (No Key)", isFreeTier = true, contextLimit = 128000)
            )
        ),
        CatalogProvider(
            id = "opencode",
            name = "OpenCode Zen (Public Quota / Key)",
            apiBase = "https://opencode.ai/zen/v1",
            npmSdk = "@ai-sdk/openai-compatible",
            docUrl = "https://opencode.ai/docs/zen/",
            noKeyRequired = true,
            keyHint = "sk-... (optional if public quota available)",
            models = listOf(
                CatalogModel("big-pickle", "Big Pickle (Public Quota)", isFreeTier = true, contextLimit = 200000),
                CatalogModel("gpt-5-nano", "GPT-5 Nano", isFreeTier = true, contextLimit = 128000),
                CatalogModel("grok-code", "Grok Code Fast", isFreeTier = true, contextLimit = 128000)
            )
        ),
        CatalogProvider(
            id = "google",
            name = "Google Gemini (Free Key)",
            apiBase = "https://generativelanguage.googleapis.com/v1beta",
            npmSdk = "@ai-sdk/google",
            docUrl = "https://aistudio.google.com/apikey",
            noKeyRequired = false,
            keyHint = "AIza...",
            models = listOf(
                CatalogModel("gemini-2.5-flash", "Gemini 2.5 Flash (Free Tier)", isFreeTier = true, contextLimit = 1048576),
                CatalogModel("gemini-2.5-pro", "Gemini 2.5 Pro", isFreeTier = false, contextLimit = 1048576)
            )
        ),
        CatalogProvider(
            id = "openrouter",
            name = "OpenRouter (Free Key)",
            apiBase = "https://openrouter.ai/api/v1",
            npmSdk = "@openrouter/ai-sdk-provider",
            docUrl = "https://openrouter.ai/keys",
            noKeyRequired = false,
            keyHint = "sk-or-v1-...",
            models = listOf(
                CatalogModel("google/gemini-2.0-flash-exp:free", "Gemini 2.0 Flash :free", isFreeTier = true, contextLimit = 1048576),
                CatalogModel("meta-llama/llama-3.3-70b-instruct:free", "Llama 3.3 70B :free", isFreeTier = true, contextLimit = 131072),
                CatalogModel("qwen/qwen-2.5-coder-32b-instruct:free", "Qwen 2.5 Coder 32B :free", isFreeTier = true, contextLimit = 32768)
            )
        ),
        CatalogProvider(
            id = "groq",
            name = "Groq (Free Key)",
            apiBase = "https://api.groq.com/openai/v1",
            npmSdk = "@ai-sdk/groq",
            docUrl = "https://console.groq.com/keys",
            noKeyRequired = false,
            keyHint = "gsk_...",
            models = listOf(
                CatalogModel("llama-3.3-70b-versatile", "Llama 3.3 70B (Free Tier)", isFreeTier = true, contextLimit = 128000),
                CatalogModel("llama-3.1-8b-instant", "Llama 3.1 8B Instant (Free Tier)", isFreeTier = true, contextLimit = 128000)
            )
        ),
        CatalogProvider(
            id = "openclaw",
            name = "OpenClaw Local Gateway",
            apiBase = "http://127.0.0.1:18789/v1",
            npmSdk = "@ai-sdk/openai-compatible",
            docUrl = "https://docs.openclaw.ai",
            noKeyRequired = false,
            keyHint = "Requires local OpenClaw on port 18789",
            models = listOf(
                CatalogModel("openclaw", "OpenClaw Default", isFreeTier = false, contextLimit = 128000)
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
                        val isFreeTier = inputCost == 0.0 || mKey.endsWith(":free")
                        val limitObj = mObj.optJSONObject("limit")
                        val ctx = limitObj?.optInt("context", 0) ?: 0
                        models.add(
                            CatalogModel(
                                id = mObj.optString("id", mKey),
                                name = mObj.optString("name", mKey),
                                isFreeTier = isFreeTier,
                                contextLimit = ctx
                            )
                        )
                    }
                    if (models.isNotEmpty()) {
                        models.sortByDescending { it.isFreeTier }
                        parsed.add(
                            CatalogProvider(
                                id = id,
                                name = if (id == "opencode") "OpenCode Zen (164 Models)" else name,
                                apiBase = apiBase,
                                npmSdk = npm,
                                docUrl = doc,
                                noKeyRequired = (id == "opencode"),
                                keyHint = if (id == "opencode") "sk-... (optional for free models)" else "Paste $name API Key",
                                models = models
                            )
                        )
                    }
                }
                val parsedIds = parsed.map { it.id }.toSet()
                val merged = listOf(builtInProviders.first()) +
                    parsed.sortedWith(compareByDescending<CatalogProvider> { it.noKeyRequired }.thenByDescending { it.hasFreeTier }.thenBy { it.name }) +
                    builtInProviders.drop(1).filter { it.id !in parsedIds }
                cachedProviders = merged
                merged
            }
        }
}
