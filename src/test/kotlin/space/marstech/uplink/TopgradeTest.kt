package space.marstech.uplink

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import space.marstech.uplink.updaters.parseTopgradeReport
import space.marstech.uplink.updaters.releaseBinaryName
import space.marstech.uplink.updaters.topgradeCommand
import space.marstech.uplink.updaters.topgradeUpdate
import java.io.File

/** topgrade as the update engine on Linux: output parsing, summary entries, and the hand-over of the other tools. */
class TopgradeTest {

    // Headings, apt counts and summary lines as printed by topgrade 18.0.0 and apt 3 on Ubuntu 26.04 (LC_ALL=C.UTF-8)
    private val output = """
        ―― 23:58:50 - System update ――
        Upgrading:
          claude-desktop

        Summary:
          Upgrading: 1, Installing: 0, Removing: 0, Not Upgrading: 2
        ―― 00:01:20 - Snap ――
        All snaps up to date.
        ―― 00:01:21 - Firmware upgrades ――
        fwupdmgr found firmware updates, but applying these is disabled in the config. Run 'fwupdmgr update' to update firmware manually.
        ―― 00:01:25 - Node Package Manager ――
        npm error code EACCES
        ―― 00:01:27 - Summary ――
        System update: OK
        Snap: OK
        Firmware: OK
        npm: FAILED
        Containers: IGNORED
        cargo: SKIPPED: cargo-update isn't installed
        Zed: SKIPPED: Cannot find "zed" in PATH
    """.trimIndent() + "\n"

    private val config = File.createTempFile("topgrade", ".toml").apply { deleteOnExit() }
    private val noReboot = File("/nonexistent/reboot-required")

    private fun run(result: ProcessResult, dryRun: Boolean = false, reboot: File = noReboot): Pair<RunContext, FakeProcessRunner> {
        val runner = FakeProcessRunner(setOf("topgrade"), listOf(listOf("env") to result))
        val ctx = RunContext(dryRun = dryRun, processRunner = runner, os = Os.LINUX)
        ctx.toolsPresent = mapOf("topgrade" to true, "cargo" to true)
        ctx.topgradeUpdate(config, reboot)
        return ctx to runner
    }

    @Test
    fun `each topgrade step lands in the matching summary list`() {
        val (ctx, _) = run(ProcessResult(1, output))
        assertEquals(listOf("System update (1 upgraded, 2 held back)", "Snap (up to date)", "Firmware"), ctx.summaryUpdated.toList())
        assertEquals(listOf("npm (topgrade)"), ctx.summaryFailed.toList())
        assertEquals(listOf("cargo (cargo-update isn't installed)"), ctx.summarySkipped.toList())
        assertEquals(
            listOf("Containers: failure ignored by the topgrade config", "firmware updates available: run 'fwupdmgr update' by hand"),
            ctx.summaryWarnings.toList(),
        )
        assertFalse(ctx.restartRequired.get())
    }

    @Test
    fun `durations come from the headings, across midnight`() {
        val (ctx, _) = run(ProcessResult(1, output))
        assertEquals(150_000L, ctx.taskDurations["topgrade: System update"])
        assertEquals(4_000L, ctx.taskDurations["topgrade: Firmware upgrades"])
    }

    @Test
    fun `coloured output is parsed too`() {
        val esc = "\u001B"
        val (ctx, _) = run(ProcessResult(0, "―― 10:00:00 - Summary ――\n$esc[1mSnap$esc[0m: $esc[1m$esc[32mOK$esc[0m\n"))
        assertEquals(listOf("Snap"), ctx.summaryUpdated.toList())
    }

    @Test
    fun `post-commands run after the summary do not hide it`() {
        val report = parseTopgradeReport("―― 10:00:00 - Summary ――\nSnap: OK\n―― 10:00:05 - Clean up ――\ndone\n")
        assertEquals(listOf("Snap"), report.steps.map { it.name })
        assertNull(report.interruptedIn)
        assertTrue(report.durations.isEmpty())
    }

    @Test
    fun `refreshed snaps are counted`() {
        val report = parseTopgradeReport(
            "―― 10:00:00 - Snap ――\nfirefox 162.0.1-1 from Mozilla✓ refreshed\ncore24 20261106 from Canonical✓ refreshed\n" +
                "―― 10:00:09 - Summary ――\nSnap: OK\n"
        )
        assertEquals("2 refreshed", report.details["Snap"])
    }

    @Test
    fun `a timeout names the step it interrupted`() {
        val (ctx, _) = run(ProcessResult(124, output.substringBefore("―― 00:01:27")))
        assertEquals(listOf("topgrade (timed out after 240m during Node Package Manager)"), ctx.summaryFailed.toList())
        assertTrue(ctx.summaryUpdated.isEmpty())
        assertTrue(ctx.summaryWarnings.none { "root" in it })
        assertTrue(
            "topgrade stopped before its summary, results to check in the log: " +
                "System update (1 upgraded, 2 held back), Snap (up to date), Firmware upgrades" in ctx.summaryWarnings
        )
    }

    @Test
    fun `a timeout during the system step warns that apt may still run`() {
        val (ctx, _) = run(ProcessResult(124, output.substringBefore("―― 00:01:20")))
        assertTrue(ctx.summaryWarnings.single().startsWith("System update may still be running as root"))
    }

    @Test
    fun `without topgrade, a full run warns and --only topgrade fails`() {
        fun ctx(only: String?) = RunContext(onlyTool = only, processRunner = FakeProcessRunner(), os = Os.LINUX).apply { topgradeUpdate(config, noReboot) }
        assertEquals(1, ctx(null).summaryWarnings.size)
        assertTrue(ctx(null).summaryFailed.isEmpty())
        assertEquals(1, ctx("topgrade").summaryFailed.size)
    }

    @Test
    fun `a failure without a failed step, or a success without a summary, is reported`() {
        assertEquals(listOf("topgrade (exit 2)"), run(ProcessResult(2, "error: bad config\n")).first.summaryFailed.toList())
        assertTrue(run(ProcessResult(0, "")).first.summaryWarnings.single().contains("no step result"))
    }

    @Test
    fun `a pending restart is flagged, except in dry-run`() {
        val flag = File.createTempFile("reboot-required", "").apply { deleteOnExit() }
        assertTrue(run(ProcessResult(0, output), reboot = flag).first.restartRequired.get())
        assertFalse(run(ProcessResult(0, output), dryRun = true, reboot = flag).first.restartRequired.get())
    }

    @Test
    fun `topgrade never prompts, and dry-run is passed on`() {
        val (_, runner) = run(ProcessResult(0, output), dryRun = true)
        val cmd = runner.calls.single { it.first() == "env" }
        assertEquals(listOf("env", "LANGUAGE=en", "LANG=C.UTF-8", "LC_ALL=C.UTF-8", "topgrade", "--config", config.path), cmd.take(7))
        assertTrue(cmd.containsAll(listOf("--no-tmux", "--no-ask-retry", "--show-skipped", "--dry-run")))
        assertFalse(run(ProcessResult(0, output)).second.calls.any { "--dry-run" in it })
    }

    @Test
    fun `a tool disabled in the config is disabled in topgrade too`() {
        val cmd = topgradeCommand(config, setOf(Tool.NPM, Tool.GH, Tool.BACKUP_KEEWEB), dryRun = false)
        assertEquals(listOf("--disable", "node", "github_cli_extensions"), cmd.takeLast(3))
        assertFalse("--disable" in topgradeCommand(config, emptySet(), dryRun = false))
    }

    @Test
    fun `a system step topgrade could not run is a failure, not a silent skip`() {
        val skipped = "―― 10:00:00 - Summary ――\nSystem update: SKIPPED: Could not find sudo\nSnap: SKIPPED: Could not find sudo\n" +
            "Flatpak: SKIPPED: Could not find sudo\nZed: SKIPPED: Cannot find \"zed\" in PATH\npipx: OK\n"
        val runner = FakeProcessRunner(responses = listOf(listOf("env") to ProcessResult(0, skipped)))
        val ctx = RunContext(processRunner = runner, os = Os.LINUX)
        ctx.toolsPresent = mapOf("topgrade" to true, "snap" to true)
        ctx.topgradeUpdate(config, noReboot)
        assertEquals(listOf("System update: skipped by topgrade (Could not find sudo)"), ctx.summaryFailed.toList())
        assertEquals(listOf("Snap (Could not find sudo)", "Flatpak (Could not find sudo)"), ctx.summarySkipped.toList())
    }

    @Test
    fun `a missing topgrade config is a failure, and topgrade is not run`() {
        val runner = FakeProcessRunner(setOf("topgrade"))
        val ctx = RunContext(processRunner = runner, os = Os.LINUX)
        ctx.topgradeUpdate(File("/nonexistent/topgrade.toml"), noReboot)
        assertTrue(ctx.summaryFailed.single().contains("config not found"))
        assertTrue(runner.calls.none { it.first() == "env" })
    }

    @Test
    fun `the tools topgrade updates are left to it, only when it runs`() {
        fun ctx(os: Os, installed: Boolean, only: String? = null) =
            RunContext(onlyTool = only, processRunner = FakeProcessRunner(), os = os).apply { toolsPresent = mapOf("topgrade" to installed) }
        assertTrue(ctx(Os.LINUX, installed = true).runsViaTopgrade(Tool.NPM))
        assertFalse(ctx(Os.LINUX, installed = true).runsViaTopgrade(Tool.SELFUPDATE))
        assertFalse(ctx(Os.LINUX, installed = false).runsViaTopgrade(Tool.NPM))
        assertFalse(ctx(Os.LINUX, installed = true, only = "npm").runsViaTopgrade(Tool.NPM))
        assertFalse(ctx(Os.MACOS, installed = true).runsViaTopgrade(Tool.NPM))
    }

    @Test
    fun `a tool of another system never runs, even with --only`() {
        assertFalse(RunContext(onlyTool = "brew", os = Os.LINUX).shouldRun("brew"))
        assertFalse(RunContext(os = Os.MACOS).shouldRun("topgrade"))
        assertTrue(RunContext(os = Os.LINUX).shouldRun("topgrade"))
    }

    @Test
    fun `self-update picks the binary of the running system (MARSTECH-992)`() {
        assertEquals("marstech-uplink-linux-x86_64", releaseBinaryName(Os.LINUX, "x86_64"))
        assertNull(releaseBinaryName(Os.LINUX, "aarch64"))
        assertEquals("marstech-uplink-osx-aarch_64", releaseBinaryName(Os.MACOS, "arm64"))
        assertEquals("marstech-uplink-osx-x86_64", releaseBinaryName(Os.MACOS, "x86_64"))
    }

    @Test
    fun `os name detection`() {
        assertEquals(Os.MACOS, Os.of("Mac OS X"))
        assertEquals(Os.LINUX, Os.of("Linux"))
    }

    @Test
    fun `closeStdin makes a command reading stdin end at once`() {
        assertEquals(1, RunContext().runCaptured("sh", "-c", "read answer", timeoutSeconds = 10, closeStdin = true).exitCode)
    }
}
