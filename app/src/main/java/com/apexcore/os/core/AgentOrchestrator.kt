package com.apexcore.os.core

import android.accessibilityservice.AccessibilityService
import android.content.Context
import com.apexcore.os.phone.ApexAccessibilityService
import com.apexcore.os.phone.FileWorkspaceManager
import com.apexcore.os.phone.PythonRunner
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

enum class AgentRole(val title: String, val subtitle: String) {
    OPENCLAW("OpenClaw", "Gateway & Task Router"),
    OPENCODE("OpenCode", "Coding, Files & Providers"),
    ANTIGRAVITY("Antigravity", "Reasoning & Verification"),
    SKYSURF_ADB("SkySurf + ADB", "Screen & Device Control")
}

enum class SwarmMode {
    UNIFIED,
    MORPHED,
    SPLIT_PARALLEL
}

data class WorkerResult(
    val role: AgentRole,
    val status: String,
    val summary: String
)

data class ExecutionOutcome(
    val reply: String,
    val workers: List<WorkerResult>,
    val actionLogs: List<String>
)

/**
 * Multi-Step Autonomous Morph & Split Orchestrator:
 * - Gathers live screen + workspace context in parallel.
 * - Runs up to 5 autonomous AI -> Action -> Observation turns until finished.
 */
class AgentOrchestrator {

    fun classifyMode(prompt: String, enabledAgents: Set<AgentRole>): SwarmMode {
        val lower = prompt.lowercase()
        val isComplex = lower.contains(" and ") ||
            lower.contains("build") ||
            lower.contains("fix") ||
            lower.contains("file") ||
            lower.split(" ").size > 6
        return if (isComplex && enabledAgents.size >= 2) {
            SwarmMode.SPLIT_PARALLEL
        } else {
            SwarmMode.MORPHED
        }
    }

    suspend fun execute(
        context: Context,
        store: AppSettingsStore,
        prompt: String,
        historySnippet: String,
        enabledAgents: Set<AgentRole>,
        onWorkerUpdate: (WorkerResult) -> Unit
    ): ExecutionOutcome = coroutineScope {
        val targets = if (enabledAgents.isEmpty()) listOf(AgentRole.OPENCODE) else enabledAgents.toList()
        val svc = ApexAccessibilityService.instance
        val screenLines = svc?.readScreenSummary().orEmpty()
        val hasStorage = FileWorkspaceManager.hasStorageAccess(context)

        val workerJobs = targets.map { role ->
            async {
                onWorkerUpdate(WorkerResult(role, "Running", "Preparing..."))
                val res = when (role) {
                    AgentRole.OPENCLAW -> WorkerResult(role, "Ready", "${store.activeProviderName} · ${store.activeModelId}")
                    AgentRole.OPENCODE -> {
                        val filesNote = if (hasStorage) "Files ready (${store.workspacePath})" else "Storage permission off"
                        WorkerResult(role, "Ready", filesNote)
                    }
                    AgentRole.ANTIGRAVITY -> WorkerResult(role, "Thinking", "Calling ${store.activeModelId}...")
                    AgentRole.SKYSURF_ADB -> {
                        val a11y = if (svc != null) "${screenLines.size} screen items" else "Accessibility off"
                        WorkerResult(role, "Ready", a11y)
                    }
                }
                onWorkerUpdate(res)
                res
            }
        }
        val initialWorkers = workerJobs.awaitAll()

        val systemPrompt = """
            You are Apex Core OS, an autonomous Android multi-agent assistant.
            Active Agents: ${targets.joinToString { it.title }}
            Workspace Path: ${store.workspacePath} (Storage Access: $hasStorage)
            Accessibility Connected: ${svc != null}

            If you need to inspect files, run Python, or control the phone, emit ACTION lines (one per line) and wait for the observation:
            ACTION: OPEN <app name>
            ACTION: TAP <node id or label>
            ACTION: TYPE <node id> | <text>
            ACTION: SCROLL <up|down>
            ACTION: BACK
            ACTION: HOME
            ACTION: FILE_LIST <directory path>
            ACTION: FILE_READ <file path>
            ACTION: FILE_WRITE <file path> | <content>
            ACTION: PYTHON_RUN <single-line python code>

            When the task is complete and no more actions are needed, give your final clear English reply without any ACTION: lines.
        """.trimIndent()

        val turns = mutableListOf(
            ChatTurn(
                role = "user",
                text = buildString {
                    if (historySnippet.isNotBlank()) append("Recent context:\n$historySnippet\n\n")
                    if (screenLines.isNotEmpty()) append("Current screen elements:\n${screenLines.joinToString("\n")}\n\n")
                    append("User request: $prompt")
                }
            )
        )

        val allActionLogs = mutableListOf<String>()
        var finalReply = "Done."

        // Multi-step autonomous loop (up to 5 steps)
        for (step in 1..5) {
            var aiResult = LiveBrainClient.ask(store, systemPrompt, turns)
            // Automatic fallback to Built-in Free if OpenCode public quota hits 429/unavailable
            if (aiResult.isFailure && store.activeProviderId == "opencode" && store.getApiKey("opencode").isBlank()) {
                aiResult = LiveBrainClient.askDirect(
                    providerId = "builtin_free",
                    apiBase = "https://text.pollinations.ai/openai",
                    apiKey = "",
                    modelId = "openai",
                    systemPrompt = systemPrompt,
                    turns = turns
                )
            }
            val rawReply = aiResult.getOrElse { err ->
                val updated = initialWorkers.map {
                    if (it.role == AgentRole.ANTIGRAVITY) {
                        it.copy(status = "Error", summary = err.message ?: "API failed")
                    } else it
                }
                updated.forEach(onWorkerUpdate)
                return@coroutineScope ExecutionOutcome(
                    reply = "Could not reach ${store.activeProviderName}: ${err.message}",
                    workers = updated,
                    actionLogs = allActionLogs
                )
            }

            turns.add(ChatTurn("assistant", rawReply))

            val stepActions = mutableListOf<String>()
            val cleanLines = mutableListOf<String>()
            for (line in rawReply.lines()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("ACTION:", ignoreCase = true)) {
                    stepActions.add(trimmed.substringAfter(":").trim())
                } else {
                    cleanLines.add(line)
                }
            }

            finalReply = cleanLines.joinToString("\n").trim().ifBlank { finalReply }
            if (stepActions.isEmpty()) break

            val observations = mutableListOf<String>()
            for (cmd in stepActions) {
                val obs = runAction(context, svc, cmd)
                allActionLogs.add("Step $step: $obs")
                observations.add(obs)
                delay(300)
            }

            val updatedScreen = svc?.readScreenSummary().orEmpty()
            turns.add(
                ChatTurn(
                    role = "user",
                    text = buildString {
                        append("Action observations:\n${observations.joinToString("\n")}")
                        if (updatedScreen.isNotEmpty()) {
                            append("\n\nUpdated screen elements:\n${updatedScreen.joinToString("\n")}")
                        }
                    }
                )
            )
        }

        val finalWorkers = initialWorkers.map { w ->
            when (w.role) {
                AgentRole.ANTIGRAVITY -> w.copy(status = "Done", summary = "Completed via ${store.activeModelId}")
                AgentRole.SKYSURF_ADB -> w.copy(
                    status = "Done",
                    summary = if (allActionLogs.isEmpty()) w.summary else "${allActionLogs.size} action(s) executed"
                )
                else -> w.copy(status = "Done")
            }
        }
        finalWorkers.forEach(onWorkerUpdate)

        ExecutionOutcome(
            reply = finalReply,
            workers = finalWorkers,
            actionLogs = allActionLogs
        )
    }

    private suspend fun runAction(
        context: Context,
        svc: ApexAccessibilityService?,
        cmd: String
    ): String {
        val upper = cmd.uppercase()
        return when {
            upper.startsWith("OPEN ") -> {
                val app = cmd.substring(5).trim()
                if (svc?.launchAppByName(app) == true) "Opened $app" else "Could not open $app"
            }
            upper.startsWith("TAP ") -> {
                val target = cmd.substring(4).trim()
                val idx = target.toIntOrNull()
                val ok = if (idx != null) svc?.tapByIndex(idx) == true else svc?.tapByLabel(target) == true
                if (ok) "Tapped $target" else "Tap failed for $target"
            }
            upper.startsWith("TYPE ") -> {
                val rest = cmd.substring(5).trim()
                val parts = rest.split("|", limit = 2)
                val ok = if (parts.size == 2) {
                    svc?.typeText(parts[0].trim().toIntOrNull(), parts[1].trim()) == true
                } else {
                    svc?.typeText(null, rest) == true
                }
                if (ok) "Typed text" else "Type failed (no editable field)"
            }
            upper.startsWith("SCROLL ") -> {
                val down = !upper.contains("UP")
                if (svc?.scroll(down) == true) "Scrolled ${if (down) "down" else "up"}" else "Scroll failed"
            }
            upper == "BACK" -> {
                if (svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) == true) "Pressed Back" else "Back failed"
            }
            upper == "HOME" -> {
                if (svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) == true) "Pressed Home" else "Home failed"
            }
            upper.startsWith("FILE_LIST ") -> {
                val path = cmd.substring(10).trim()
                FileWorkspaceManager.listFiles(path).fold(
                    onSuccess = { list -> "Files in $path:\n${list.joinToString("\n")}" },
                    onFailure = { "File list error: ${it.message}" }
                )
            }
            upper.startsWith("FILE_READ ") -> {
                val path = cmd.substring(10).trim()
                FileWorkspaceManager.readFile(path).fold(
                    onSuccess = { content -> "Read $path (${content.length} chars):\n$content" },
                    onFailure = { "File read error: ${it.message}" }
                )
            }
            upper.startsWith("FILE_WRITE ") -> {
                val rest = cmd.substring(11).trim()
                val parts = rest.split("|", limit = 2)
                if (parts.size < 2) "Invalid FILE_WRITE syntax"
                else FileWorkspaceManager.writeFile(parts[0].trim(), parts[1].trim()).fold(
                    onSuccess = { it },
                    onFailure = { "File write error: ${it.message}" }
                )
            }
            upper.startsWith("PYTHON_RUN ") -> {
                val code = cmd.substring(11).trim()
                PythonRunner.runScript(code, context.cacheDir).fold(
                    onSuccess = { "Python output:\n$it" },
                    onFailure = { "Python error: ${it.message}" }
                )
            }
            else -> "Ignored unknown action: $cmd"
        }
    }
}
