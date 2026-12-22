package com.apexcore.os.core

/**
 * SkySurf-inspired local fast-path commands that execute immediately on-device
 * without calling any cloud AI or burning battery.
 */
sealed interface FastCommand {
    data object GoHome : FastCommand
    data object GoBack : FastCommand
    data object OpenRecents : FastCommand
    data object OpenNotifications : FastCommand
    data class OpenApp(val query: String) : FastCommand
    data class Scroll(val down: Boolean) : FastCommand
}

object FastCommands {
    fun match(input: String): FastCommand? {
        val text = input.trim().lowercase()
        return when {
            text == "home" || text == "go home" -> FastCommand.GoHome
            text == "back" || text == "go back" -> FastCommand.GoBack
            text == "recents" || text == "recent apps" -> FastCommand.OpenRecents
            text == "notifications" -> FastCommand.OpenNotifications
            text == "scroll down" -> FastCommand.Scroll(down = true)
            text == "scroll up" -> FastCommand.Scroll(down = false)
            text.startsWith("open ") -> FastCommand.OpenApp(text.removePrefix("open ").trim())
            else -> null
        }
    }
}
