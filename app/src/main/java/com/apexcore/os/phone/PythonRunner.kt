package com.apexcore.os.phone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * Executes Python scripts if python3 is available in PATH or Termux environment.
 */
object PythonRunner {

    private val candidateBinaries = listOf(
        "python3",
        "/data/data/com.termux/files/usr/bin/python3",
        "/data/user/0/ai.antigem/files/usr/bin/python3"
    )

    suspend fun runScript(code: String, cacheDir: File): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val bin = candidateBinaries.firstOrNull { path ->
                if (path == "python3") {
                    runCatching { ProcessBuilder("which", "python3").start().waitFor() == 0 }.getOrDefault(false)
                } else {
                    File(path).canExecute()
                }
            } ?: error("python3 runtime is not accessible inside app sandbox. Install Termux or use a local bridge.")

            val scriptFile = File(cacheDir, "apex_script.py")
            scriptFile.writeText(code)
            val process = ProcessBuilder(bin, scriptFile.absolutePath)
                .redirectErrorStream(true)
                .start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val exit = process.waitFor()
            if (exit == 0) output.trim().ifBlank { "(no output)" } else error("Exit $exit: ${output.trim()}")
        }
    }
}
