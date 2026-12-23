package com.apexcore.os

import com.apexcore.os.core.AgentOrchestrator
import com.apexcore.os.core.AgentRole
import com.apexcore.os.core.FastCommand
import com.apexcore.os.core.FastCommands
import com.apexcore.os.core.ProviderCatalog
import com.apexcore.os.core.RiskGuard
import com.apexcore.os.core.SwarmMode
import org.junit.Assert.*
import org.junit.Test

class CoreTests {

    @Test
    fun fastCommandsMatchLocalActions() {
        assertEquals(FastCommand.GoHome, FastCommands.match("home"))
        assertEquals(FastCommand.GoBack, FastCommands.match("  Go Back "))
        assertEquals(FastCommand.Scroll(down = true), FastCommands.match("scroll down"))
        assertEquals(FastCommand.OpenApp("chrome"), FastCommands.match("open Chrome"))
        assertNull(FastCommands.match("write a python script to sort numbers"))
    }

    @Test
    fun riskGuardCatchesSensitiveActions() {
        assertTrue(RiskGuard.evaluate("pay 500 rupees now").requiresApproval)
        assertTrue(RiskGuard.evaluate("delete /sdcard/notes.txt").requiresApproval)
        assertTrue(RiskGuard.evaluate("TAP Delete").requiresApproval)
        assertFalse(RiskGuard.evaluate("open Chrome and check weather").requiresApproval)
    }

    @Test
    fun orchestratorClassifiesMorphVsSplit() {
        val orch = AgentOrchestrator()
        val all = AgentRole.entries.toSet()
        assertEquals(SwarmMode.MORPHED, orch.classifyMode("hello", all))
        assertEquals(SwarmMode.SPLIT_PARALLEL, orch.classifyMode("build a new file and fix the bug", all))
    }

    @Test
    fun builtInProviderIncludesWorkingNoKeyDefault() {
        val builtIn = ProviderCatalog.builtInProviders.first()
        assertEquals("builtin_free", builtIn.id)
        assertTrue(builtIn.noKeyRequired)
        assertTrue(builtIn.models.any { it.id == "openai" })
    }
}
