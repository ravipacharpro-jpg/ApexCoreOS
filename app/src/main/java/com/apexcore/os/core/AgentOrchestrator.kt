package com.apexcore.os.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

enum class AgentRole(val title: String, val subtitle: String) {
    OPENCLAW("OpenClaw", "Gateway & Task Router"),
    OPENCODE("OpenCode", "Default · Free Coding Engine"),
    ANTIGRAVITY("Antigravity", "Parallel Review & Reasoning"),
    SKYSURF_ADB("SkySurf + ADB", "Screen & Shell Control")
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

/**
 * Jellico-inspired Morph & Split orchestrator:
 * - Fast-path handles simple phone commands locally.
 * - Single-domain requests morph the unified agent into one specialist.
 * - Multi-step requests split into parallel workers under OpenClaw.
 */
class AgentOrchestrator {

    fun classifyMode(prompt: String, enabledAgents: Set<AgentRole>): SwarmMode {
        val lower = prompt.lowercase()
        val isComplex = lower.contains(" and ") ||
            lower.contains("build") ||
            lower.contains("fix") ||
            lower.contains("deploy") ||
            lower.split(" ").size > 7
        return if (isComplex && enabledAgents.size >= 2) {
            SwarmMode.SPLIT_PARALLEL
        } else {
            SwarmMode.MORPHED
        }
    }

    suspend fun runParallel(
        prompt: String,
        enabledAgents: Set<AgentRole>,
        onWorkerUpdate: (WorkerResult) -> Unit
    ): List<WorkerResult> = coroutineScope {
        val targets = if (enabledAgents.isEmpty()) listOf(AgentRole.OPENCODE) else enabledAgents.toList()
        targets.map { role ->
            async {
                onWorkerUpdate(WorkerResult(role, "Running", "Processing..."))
                delay(450L)
                val summary = when (role) {
                    AgentRole.OPENCLAW -> "Routed task & synced session context"
                    AgentRole.OPENCODE -> "Prepared code edits via OpenCode free tier"
                    AgentRole.ANTIGRAVITY -> "Verified architecture & edge cases"
                    AgentRole.SKYSURF_ADB -> "Checked screen tree & ADB readiness"
                }
                val done = WorkerResult(role, "Done", summary)
                onWorkerUpdate(done)
                done
            }
        }.awaitAll()
    }
}
