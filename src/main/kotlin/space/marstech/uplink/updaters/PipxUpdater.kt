package space.marstech.uplink.updaters

import space.marstech.uplink.Config
import space.marstech.uplink.RunContext
import space.marstech.uplink.runCaptured
import space.marstech.uplink.section

fun RunContext.pipxUpdate() {
    section("pipx managed tools update")

    if (!toolPresent("pipx")) {
        bufPrint("pipx not found, skipping")
        summarySkipped += "pipx (not installed)"
        return
    }

    if (dryRun) {
        bufPrint("[DRY-RUN] Would run: pipx upgrade-all")
        summaryUpdated += "pipx"
        return
    }

    // Unbuffered: without a TTY pipx's stdout is block-buffered and its success messages would land after stderr's errors
    val result = runCaptured("env", "PYTHONUNBUFFERED=1", "pipx", "upgrade-all", stream = true)
    bufPrint(result.output.trimEnd('\n'), log = false)
    if (result.exitCode != 0) {
        val warning = "pipx upgrade-all failed" + (parsePipxUpgradeFailure(result.output)?.let { ": $it" } ?: "")
        bufPrint("Warning: $warning")
        summaryWarnings += warning
    } else {
        summaryUpdated += "pipx"
    }
}

/**
 * The cause of a failed `pipx upgrade-all`, null when the output holds none of the shapes below (MARSTECH-989):
 * - the closing "The following package(s) failed to upgrade: a,b" line (pipx 1.8 and 1.19; 1.8 may wrap it),
 *   with the first error line printed before it: each package's error is printed bare, without a prefix,
 *   so the first line that is not a success or progress message is taken, e.g. "fastapi (<error>)";
 * - otherwise pipx 1.19's "Not upgrading <pkg>. It has an invalid python interpreter <path>." line;
 * - otherwise the exception line closing a Python traceback (pipx 1.8 does not catch a broken venv).
 */
internal fun parsePipxUpgradeFailure(output: String): String? {
    val lines = output.lines().map { Config.stripAnsi(it).trim() }
    val marker = "The following package(s) failed to upgrade:"
    val closing = lines.indexOfFirst { it.contains(marker) }
    if (closing < 0) return lines.firstOrNull { it.contains("invalid python interpreter") } ?: tracebackException(lines)
    // A wrapped package list continues on lines made only of package-name characters and commas; anything
    // else after the closing line is buffered stdout (success messages, wrapped paths) flushed late
    val packages = (listOf(lines[closing].substringAfter(marker)) + lines.drop(closing + 1).takeWhile { PIPX_LIST_PART.matches(it) })
        .joinToString("").split(',').map { it.trim() }.filter { it.isNotEmpty() }
    if (packages.isEmpty()) return null
    var inSuccess = false
    val cause = lines.subList(0, closing).firstOrNull { line ->
        // A success message is wrapped over several lines and ends with "(location: <venv>)"
        if (line.startsWith("upgraded package") || line.contains("is already at latest version")) inSuccess = true
        val skip = inSuccess || line.isEmpty() || PIPX_NON_ERROR.any { line.contains(it, ignoreCase = true) }
        if (inSuccess && line.endsWith(")")) inSuccess = false
        !skip
    }
    return packages.joinToString(", ") + (cause?.let { " ($it)" } ?: "")
}

/** The "Error: message" line that ends the last Python traceback in [lines], if any. */
private fun tracebackException(lines: List<String>): String? {
    val start = lines.indexOfLast { it.startsWith("Traceback (most recent call last)") }
    if (start < 0) return null
    return lines.drop(start + 1).lastOrNull { Regex("""^[A-Za-z_][\w.]*(Error|Exception)\b.*""").matches(it) }
}

/** A line of a wrapped "failed to upgrade" package list: PEP 508 name characters and commas. */
private val PIPX_LIST_PART = Regex("""[A-Za-z0-9._,-]+""")

/** Progress and pin lines of `pipx upgrade-all` that never explain a failure. */
private val PIPX_NON_ERROR = listOf(
    "No packages upgraded after running",
    "upgrading shared libraries",
    "Not upgrading pinned package",
    "\u26A0", // pipx's own warning prefix
)
