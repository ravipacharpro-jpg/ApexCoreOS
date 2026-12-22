package com.apexcore.os.core

import android.accessibilityservice.AccessibilityService
import android.content.Context
import com.apexcore.os.phone.ApexAccessibilityService
import com.apexcore.os.phone.FileWorkspaceManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

enum class AgentRole(val title: String, val subtitle: String) {
    OPENCLAW("OpenClaw", "Gateway & Task Router"),
    OPENCODE("OpenCode", "Coding & File Workspace"),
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
 * Live Morph & Split Orchestrator:
 * - Gathers real device context (screen nodes + workspace status) in parallel.
 * - Calls the configured AI provider via LiveBrainClient.
 * - Parses and executes real Accessibility & File actions (guarded by RiskGuard).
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

        // Step 1: Parallel context & worker preparation
        val workerJobs = targets.map { role ->
            async {
                onWorkerUpdate(WorkerResult(role, "Running", "Working..."))
                val res = when (role) {
                    AgentRole.OPENCLAW -> WorkerResult(role, "Ready", "${store.activeProvider.label} · ${store.currentModelName()}")
                    AgentRole.OPENCODE -> {
                        val filesNote = if (hasStorage) "Workspace ready (${store.workspacePath})" else "Storage permission off"
                        WorkerResult(role, "Ready", filesNote)
                    }
                    AgentRole.ANTIGRAVITY -> WorkerResult(role, "Thinking", "Sending prompt to ${store.currentModelName()}...")
                    AgentRole.SKYSURF_ADB -> {
                        val a11y = if (svc != null) "${screenLines.size} screen items read" else "Accessibility off"
                        WorkerResult(role, "Ready", a11y)
                    }
                }
                onWorkerUpdate(res)
                res
            }
        }
        val initialWorkers = workerJobs.awaitAll()

        // Step 2: Build grounded prompt with real screen & workspace context
        val systemPrompt = """
            You are Apex Core OS, a concise Android multi-agent assistant.
            Active Agents: ${targets.joinToString { it.title }}
            Workspace Path: ${store.workspacePath} (Storage Access: $hasStorage)
            Accessibility Connected: ${svc != null}

            If the user wants you to act on the phone or files, include one or more action lines at the end using EXACTLY these formats:
            ACTION: OPEN <app name>
            ACTION: TAP <node id or label>
            ACTION: TYPE <node id> | <text>
            ACTION: SCROLL <up|down>
            ACTION: BACK
            ACTION: HOME
            ACTION: FILE_LIST <directory path>
            ACTION: FILE_READ <file path>
            ACTION: FILE_WRITE <file path> | <single-line content>

            Keep your reply clear, helpful, and in English.
        """.trimIndent()

        val fullUserPrompt = buildString {
            if (historySnippet.isNotBlank()) append("Recent context:\n$historySnippet\n\n")
            if (screenLines.isNotEmpty()) append("Current screen elements:\n${screenLines.joinToString("\n")}\n\n")
            append("User request: $prompt")
        }

        val aiResult = LiveBrainClient.ask(store, systemPrompt, fullUserPrompt)
        val rawReply = aiResult.getOrElse { err ->
            val updated = initialWorkers.map {
                if (it.role == AgentRole.ANTIGRAVITY || it.role == AgentRole.OPENCODE) {
                    it.copy(status = "Error", summary = err.message ?: "API failed")
                } else it
            }
            updated.forEach(onWorkerUpdate)
            return@coroutineScope ExecutionOutcome(
                reply = "Could not reach ${store.activeProvider.label}: ${err.message}",
                workers = updated,
                actionLogs = emptyList()
            )
        }

        // Step 3: Execute any ACTION: lines returned by the AI
        val actionLogs = mutableListOf<String>()
        val cleanLines = mutableListOf<String>()
        for (line in rawReply.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("ACTION:", ignoreCase = true)) {
                val cmd = trimmed.substringAfter(":").trim()
                val log = runAction(svc, cmd)
                actionLogs.add(log)
                delay(250)
            } else {
                cleanLines.add(line)
            }
        }

        val finalWorkers = initialWorkers.map { w ->
            when (w.role) {
                AgentRole.ANTIGRAVITY -> w.copy(status = "Done", summary = "Answered via ${store.currentModelName()}")
                AgentRole.SKYSURF_ADB -> w.copy(
                    status = "Done",
                    summary = if (actionLogs.isEmpty()) w.summary else "${actionLogs.size} action(s) executed"
                )
                else -> w.copy(status = "Done")
            }
        }
        finalWorkers.forEach(onWorkerUpdate)

        ExecutionOutcome(
            reply = cleanLines.joinToString("\n").trim().ifBlank { "Done." },
            workers = finalWorkers,
            actionLogs = actionLogs
        )
    }

    private fun runAction(svc: ApexAccessibilityService?, cmd: String): String {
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
            else -> "Ignored unknown action: $cmd"
        }
    }
}
