package space.marstech.uplink

import space.marstech.uplink.Colors.BOLD
import space.marstech.uplink.Colors.CYAN
import space.marstech.uplink.Colors.GREEN
import space.marstech.uplink.Colors.RED
import space.marstech.uplink.Colors.RESET
import space.marstech.uplink.Colors.YELLOW
import java.util.concurrent.TimeUnit

/** Formats elapsed milliseconds as a human-readable string (e.g. "2m 34s"). */
fun formatElapsed(ms: Long): String {
    val minutes = ms / 60_000
    val seconds = (ms % 60_000) / 1_000
    return if (minutes > 0) "${minutes}m ${seconds}s" else "${seconds}s"
}

/** Prints a section header — buffered, colored. */
fun RunContext.section(title: String) {
    bufPrint()
    bufPrint("$CYAN== $title ==$RESET")
}

/** Prints a prominent phase banner on the main thread; also logs it. */
fun phaseHeader(phase: Int, title: String) {
    val bar = "$BOLD$CYAN##############################################$RESET"
    println(); println(bar)
    println("$BOLD$CYAN  Phase $phase — $title$RESET")
    println(bar); println()
    Config.appendLog("\n### Phase $phase — $title ###\n")
}

/** Prints and logs the final update summary, then sends a desktop notification. */
fun RunContext.printSummary() {
    val elapsed = formatElapsed(System.currentTimeMillis() - startTimeMs)
    val hasFailed = summaryFailed.isNotEmpty()

    printSummaryTable(elapsed)
    printFooterMessages()
    printCompletionBanner(elapsed, hasFailed)

    if (!dryRun) sendNotification(
        title = if (hasFailed) "marstech-uplink: Failures" else "marstech-uplink: Done",
        message = buildNotificationMessage(elapsed, hasFailed)
    )

    appendSummaryLog(elapsed)
}

private fun RunContext.printSummaryTable(elapsed: String) {
    println()
    println("$BOLD===============================================$RESET")
    println("$BOLD                UPDATE SUMMARY               $RESET")
    println("$BOLD===============================================$RESET")

    if (summaryUpdated.isNotEmpty()) {
        val label = if (dryRun) "Would update:" else "Updated:     "
        println("$GREEN$label $RESET${summaryUpdated.joinToString(", ")}")
    }
    if (summarySkipped.isNotEmpty())
        println("Skipped:      ${summarySkipped.joinToString(", ")}")
    if (summaryFailed.isNotEmpty())
        println("${RED}Failed:       ${summaryFailed.joinToString(", ")}$RESET")
    if (summaryWarnings.isNotEmpty())
        println("${YELLOW}Warnings:     ${summaryWarnings.joinToString("; ")}$RESET")
    println("Duration:     $elapsed")
    if (taskDurations.isNotEmpty()) {
        println("Timings:")
        taskDurations.entries
            .sortedByDescending { it.value }
            .forEach { (tool, ms) ->
                println("  $CYAN%-14s$RESET %s".format(tool, formatElapsed(ms)))
            }
    }
    println("$BOLD===============================================$RESET")
    println()
}

private fun RunContext.printFooterMessages() {
    if (dryRun) {
        println("[DRY-RUN] No changes were made.")
    } else {
        println("Please restart your terminal to apply any changes.")
        if (restartRequired.get())
            println("${RED}${BOLD}A system restart is required to complete the updates.$RESET")
        else
            println("Some updates may require a system restart to take full effect.")
    }
}

private fun printCompletionBanner(elapsed: String, hasFailed: Boolean) {
    println()
    println("$BOLD===============================================$RESET")
    if (hasFailed)
        println("${RED}${BOLD}  marstech-uplink COMPLETED WITH FAILURES     $RESET")
    else
        println("${GREEN}${BOLD}  marstech-uplink COMPLETED SUCCESSFULLY      $RESET")
    println("$BOLD  Finished in $elapsed$RESET")
    println("$BOLD===============================================$RESET")
    println("$CYAN  Log: ${Config.logFile.absolutePath}$RESET")
    println()
}

private fun RunContext.buildNotificationMessage(elapsed: String, hasFailed: Boolean) = buildString {
    if (summaryUpdated.isNotEmpty()) append("Updated: ${summaryUpdated.size} tool(s). ")
    if (hasFailed) append("Failed: ${summaryFailed.joinToString(", ")}. ")
    if (restartRequired.get()) append("Restart required. ")
    append("Finished in $elapsed.")
}

private fun RunContext.appendSummaryLog(elapsed: String) {
    Config.appendLog(buildString {
        appendLine(); appendLine(if (dryRun) "=== SUMMARY (DRY-RUN) ===" else "=== SUMMARY ===")
        if (summaryUpdated.isNotEmpty())
            appendLine("${if (dryRun) "Would update:" else "Updated:"}  ${summaryUpdated.joinToString(", ")}")
        if (summarySkipped.isNotEmpty()) appendLine("Skipped:  ${summarySkipped.joinToString(", ")}")
        if (summaryFailed.isNotEmpty()) appendLine("Failed:   ${summaryFailed.joinToString(", ")}")
        if (summaryWarnings.isNotEmpty()) appendLine("Warnings: ${summaryWarnings.joinToString("; ")}")
        appendLine("Duration: $elapsed")
        if (taskDurations.isNotEmpty()) {
            appendLine("Timings:")
            taskDurations.entries
                .sortedByDescending { it.value }
                .forEach { (tool, ms) -> appendLine("  %-14s %s".format(tool, formatElapsed(ms))) }
        }
        if (restartRequired.get()) appendLine("RESTART REQUIRED")
    })
}

fun sendNotification(title: String, message: String) {
    if (Os.current == Os.LINUX) {
        if (commandExists("notify-send")) {
            val _ = runCatching {
                ProcessBuilder("notify-send", "--app-name=marstech-uplink", title, message).start().waitFor(10, TimeUnit.SECONDS)
            }
        }
    } else if (commandExists("osascript")) {
        val _ = runCatching {
            ProcessBuilder(
                "osascript", "-e",
                """display notification "${message.replace("\"", "\\\"")}" with title "${
                    title.replace(
                        "\"",
                        "\\\""
                    )
                }""""
            ).start().waitFor()
        }
    }
}