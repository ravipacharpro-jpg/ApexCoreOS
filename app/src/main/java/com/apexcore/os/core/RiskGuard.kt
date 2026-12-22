package com.apexcore.os.core

/**
 * Blocks sensitive actions (payments, deletions, pushes, account changes)
 * until the user explicitly confirms on screen.
 */
object RiskGuard {
    private val riskyKeywords = listOf(
        "pay", "buy", "purchase", "checkout", "transfer", "send money",
        "delete", "remove", "erase", "format", "uninstall",
        "push", "force", "deploy", "reset password", "revoke"
    )

    fun evaluate(actionDescription: String): RiskAssessment {
        val lower = actionDescription.lowercase()
        val matched = riskyKeywords.firstOrNull { lower.contains(it) }
        return if (matched != null) {
            RiskAssessment(
                requiresApproval = true,
                reason = "Sensitive action detected ($matched): \"$actionDescription\""
            )
        } else {
            RiskAssessment(requiresApproval = false, reason = "")
        }
    }
}

data class RiskAssessment(
    val requiresApproval: Boolean,
    val reason: String
)
