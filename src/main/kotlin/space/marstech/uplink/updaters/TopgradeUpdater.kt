package space.marstech.uplink.updaters

import space.marstech.uplink.Colors.RED
import space.marstech.uplink.Colors.RESET
import space.marstech.uplink.Colors.YELLOW
import space.marstech.uplink.Config
import space.marstech.uplink.RunContext
import space.marstech.uplink.Tool
import space.marstech.uplink.runCaptured
import space.marstech.uplink.section
import java.io.File
import java.time.Duration
import java.time.LocalTime

/** One line of topgrade's final summary: `Snap: OK`, `npm: FAILED`, `Zed: SKIPPED: reason`. */
internal data class TopgradeStep(val name: String, val status: String, val reason: String? = null)

/** What marstech-uplink reads from a topgrade run (ANSI codes already stripped). */
internal data class TopgradeReport(
    val steps: List<TopgradeStep>,
    /** Seconds per section, from the clock topgrade prints in its headings (`display_time = true`). */
    val durations: Map<String, Long>,
    /** Section running when the output stopped; null once topgrade reached its summary. */
    val interruptedIn: String?,
    /** Sections finished before the interruption: topgrade only gives their results in its summary. */
    val unreported: List<String>,
    /** What a step changed, keyed by step name, for the steps whose output says so (apt, snap). */
    val details: Map<String, String>,
    val firmwareAvailable: Boolean,
)

private val HEADING = Regex("""^―+ (?:(\d{2}:\d{2}:\d{2}) - )?(.+?) ―+$""")
private val STEP_RESULT = Regex("""^(.+?): (OK|FAILED|IGNORED|SKIPPED)(?:: (.*))?$""")
private val APT_COUNTS = Regex("""Upgrading: (\d+), Installing: (\d+), Removing: (\d+), Not Upgrading: (\d+)""")
private val SNAP_REFRESHED = Regex("""^\S+ .*\bfrom .+ refreshed$""")

private const val SUMMARY = "Summary"
private const val SYSTEM = "System update"
private const val SNAP = "Snap"
/** Reason topgrade gives when a step needs sudo and none was found: the tool is there but was not updated. */
private const val MISSING_SUDO = "Could not find sudo"
private const val SECONDS_PER_DAY = 86_400L

/** Parses the output of topgrade 18 (non-interactive, `LC_ALL=C.UTF-8`). */
internal fun parseTopgradeReport(output: String): TopgradeReport {
    val sections = mutableListOf<Triple<String, LocalTime?, MutableList<String>>>()
    output.lineSequence().map { it.trimEnd() }.forEach { line ->
        val heading = HEADING.find(line)
        if (heading != null) {
            val time = heading.groupValues[1].takeIf { it.isNotEmpty() }?.let(LocalTime::parse)
            sections += Triple(heading.groupValues[2], time, mutableListOf())
        } else {
            sections.lastOrNull()?.third?.add(line)
        }
    }
    // Not always the last section: topgrade runs its post_commands, each with a heading, after the summary
    val summary = sections.lastOrNull { it.first == SUMMARY }

    val durations = linkedMapOf<String, Long>()
    sections.zipWithNext { (name, start, _), (_, end, _) ->
        if (start != null && end != null && name != SUMMARY) {
            // A run may cross midnight: the headings carry no date
            val seconds = Math.floorMod(Duration.between(start, end).seconds, SECONDS_PER_DAY)
            durations.merge(name, seconds, Long::plus)
        }
    }

    fun linesOf(name: String) = sections.filter { it.first == name }.flatMap { it.third }
    val details = buildMap {
        linesOf(SYSTEM).firstNotNullOfOrNull { APT_COUNTS.find(it) }?.let { put(SYSTEM, aptDetail(it)) }
        val snap = linesOf(SNAP)
        val refreshed = snap.count { SNAP_REFRESHED.matches(it) }
        if (refreshed > 0) put(SNAP, "$refreshed refreshed")
        else if (snap.any { it.startsWith("All snaps up to date") }) put(SNAP, "up to date")
    }

    return TopgradeReport(
        steps = summary?.third.orEmpty().mapNotNull { line ->
            STEP_RESULT.find(line)?.let { m ->
                TopgradeStep(m.groupValues[1], m.groupValues[2], m.groupValues[3].takeIf { it.isNotBlank() })
            }
        },
        durations = durations,
        interruptedIn = if (summary != null) null else sections.lastOrNull()?.first,
        unreported = if (summary != null) emptyList() else sections.dropLast(1).map { it.first }.distinct(),
        details = details,
        firmwareAvailable = "fwupdmgr found firmware updates" in output,
    )
}

private fun aptDetail(match: MatchResult): String {
    val (upgraded, installed, removed, held) = match.destructured
    return listOf(upgraded to "upgraded", installed to "installed", removed to "removed", held to "held back")
        .filter { (count, _) -> count != "0" }
        .joinToString(", ") { (count, what) -> "$count $what" }
        .ifEmpty { "up to date" }
}

/**
 * Runs topgrade, which performs the updates on Linux, and turns its output into the run report:
 * one summary entry per step, its duration, the failures and whether a restart is pending.
 *
 * @param rebootFlag file Debian and Ubuntu create when an installed update needs a restart
 */
fun RunContext.topgradeUpdate(
    configFile: File = File(Config.appConfig.topgrade.configFile),
    rebootFlag: File = File("/var/run/reboot-required"),
) {
    section("System and tool updates (topgrade)")

    if (!toolPresent("topgrade")) {
        bufPrint("${YELLOW}topgrade not found, the system packages are not updated$RESET")
        val message = "topgrade not installed: system packages (apt, snap, flatpak) were not updated"
        if (onlyTool != null) summaryFailed += message else summaryWarnings += message
        return
    }
    // Without its reviewed config, topgrade would run every step it knows, with prompts
    if (!configFile.isFile) {
        bufPrint("${RED}topgrade config not found: $configFile$RESET")
        summaryFailed += "topgrade (config not found: $configFile, set config_file in [topgrade])"
        return
    }

    val timeoutMinutes = Config.appConfig.topgrade.timeoutMinutes
    val cmd = topgradeCommand(configFile, Config.appConfig.tools.disabled, dryRun)
    // --show-skipped lists every tool topgrade knows (over 100): keep the system step and what is installed here
    val expectedSteps = buildSet {
        add(SYSTEM)
        if (toolPresent("snap")) add(SNAP)
        Tool.entries.filter(::installedHere).mapNotNullTo(this) { it.topgrade?.label }
    }
    val result = runCaptured(
        *cmd.toTypedArray(),
        timeoutSeconds = timeoutMinutes * 60L,
        stream = true,
        lineFilter = { line ->
            val step = STEP_RESULT.find(Config.stripAnsi(line))
            step == null || step.groupValues[2] != "SKIPPED" || step.groupValues[1] in expectedSteps ||
                step.groupValues[3] == MISSING_SUDO
        },
        closeStdin = true,
    )
    bufPrint(result.output.trimEnd(), log = false)

    val report = parseTopgradeReport(Config.stripAnsi(result.output))
    recordTopgradeReport(report)
    recordTopgradeExit(result.exitCode, report, timeoutMinutes)

    if (!dryRun && rebootFlag.exists()) {
        bufPrint("${YELLOW}Warning: a system restart is required$RESET")
        restartRequired.set(true)
        summaryWarnings += "system restart required"
    }
}

/** [disabled] tools are turned off in topgrade as well: its own config adds to `--disable`, never replaces it. */
internal fun topgradeCommand(configFile: File, disabled: Set<Tool>, dryRun: Boolean): List<String> = buildList {
    addAll(listOf("env", "LANGUAGE=en", "LANG=C.UTF-8", "LC_ALL=C.UTF-8", "topgrade", "--config", configFile.path))
    // LANG as well as LC_ALL: snap, run through sudo, answers in the language of LANG
    // --no-tmux: with run_in_tmux in its config, topgrade would leave this process and its timeout
    addAll(listOf("--no-tmux", "--no-ask-retry", "--notify-end", "never", "--show-skipped"))
    if (dryRun) add("--dry-run")
    val steps = disabled.mapNotNull { it.topgrade?.id }
    if (steps.isNotEmpty()) { add("--disable"); addAll(steps) }
}

private fun RunContext.installedHere(tool: Tool): Boolean =
    tool.binaries.any(::toolPresent) || tool.homeDir?.let { File(Config.HOME, it).isDirectory } == true

private fun RunContext.recordTopgradeReport(report: TopgradeReport) {
    report.steps.forEach { step ->
        val reason = step.reason?.let { " ($it)" }.orEmpty()
        when (step.status) {
            "OK"     -> summaryUpdated += step.name + report.details[step.name]?.let { " ($it)" }.orEmpty()
            "FAILED" -> summaryFailed += "${step.name} (topgrade)"
            "IGNORED" -> summaryWarnings += "${step.name}: failure ignored by the topgrade config$reason"
            // A step disabled in the config prints nothing: topgrade could not run this one (no sudo, for instance)
            else -> if (step.name == SYSTEM) summaryFailed += "$SYSTEM: skipped by topgrade$reason"
                    else summarySkipped += "${step.name}$reason"
        }
    }
    report.durations.filterValues { it > 0 }.forEach { (name, seconds) -> taskDurations["topgrade: $name"] = seconds * 1_000 }
    if (report.firmwareAvailable) summaryWarnings += "firmware updates available: run 'fwupdmgr update' by hand"
}

private fun RunContext.recordTopgradeExit(exitCode: Int, report: TopgradeReport, timeoutMinutes: Int) {
    val during = report.interruptedIn?.let { " during $it" }.orEmpty()
    if (report.unreported.isNotEmpty()) {
        val steps = report.unreported.joinToString(", ") { name -> name + report.details[name]?.let { " ($it)" }.orEmpty() }
        summaryWarnings += "topgrade stopped before its summary, results to check in the log: $steps"
    }
    when {
        exitCode == 124 -> {
            summaryFailed += "topgrade (timed out after ${timeoutMinutes}m$during)"
            // Started through sudo: this process may not be allowed to stop them
            if (report.interruptedIn in setOf(SYSTEM, SNAP))
                summaryWarnings += "${report.interruptedIn} may still be running as root: check with 'dpkg --audit' before the next run"
        }
        exitCode != 0 && report.steps.none { it.status == "FAILED" } -> summaryFailed += "topgrade (exit $exitCode$during)"
        exitCode == 0 && report.steps.isEmpty() ->
            summaryWarnings += "topgrade: no step result found in its output, check the log"
    }
}
