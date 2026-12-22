package com.apexcore.os.phone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Optional ADB / shell bridge for deeper device automation when enabled by the user.
 */
object AdbBridge {

    suspend fun checkAvailability(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val process = ProcessBuilder("which", "adb").start()
            process.waitFor() == 0
        }.getOrDefault(false)
    }

    suspend fun runSafeCommand(vararg command: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val code = process.waitFor()
            if (code == 0) output.trim() else error("Exit $code: ${output.trim()}")
        }
    }
}
