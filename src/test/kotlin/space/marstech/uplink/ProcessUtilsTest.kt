package space.marstech.uplink

import space.marstech.uplink.updaters.*

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

class ProcessUtilsTest {

    @Test
    fun `commandExists returns true for known system command`() {
        assertTrue(commandExists("ls"))
    }

    @Test
    fun `commandExists returns false for nonexistent command`() {
        assertFalse(commandExists("zzz-this-command-does-not-exist-xxx"))
    }

    @Test
    fun `runProcess returns zero exit code for successful command`() {
        val ctx = RunContext(dryRun = true)
        val code = ctx.runProcess("true")
        assertEquals(0, code)
    }

    @Test
    fun `runProcess returns non-zero exit code for failing command`() {
        val ctx = RunContext(dryRun = true)
        val code = ctx.runProcess("false")
        assertNotEquals(0, code)
    }

    @Test
    fun `captureOutput returns command output`() {
        val ctx = RunContext(dryRun = true)
        val output = ctx.captureOutput("echo", "hello-uplink")
        assertEquals("hello-uplink", output)
    }

    @Test
    fun `captureOutput returns null for unknown command`() {
        val ctx = RunContext(dryRun = true)
        val output = ctx.captureOutput("zzz-nonexistent-cmd-xxx")
        assertNull(output)
    }

    @Test
    fun `runCaptured captures output and exit code`() {
        val ctx = RunContext(dryRun = true)
        val result = ctx.runCaptured("echo", "uplink-test")
        assertEquals(0, result.exitCode)
        assertTrue(result.output.contains("uplink-test"))
    }

    @Test
    fun `runCaptured returns non-zero exit code for failing command`() {
        val ctx = RunContext(dryRun = true)
        val result = ctx.runCaptured("false")
        assertNotEquals(0, result.exitCode)
    }

    @Test
    fun `shouldRun returns true when no filter is set`() {
        val ctx = RunContext(os = Os.MACOS)
        assertTrue(ctx.shouldRun("brew"))
        assertTrue(ctx.shouldRun("npm"))
    }

    @Test
    fun `shouldRun returns true only for matching tool`() {
        val ctx = RunContext(os = Os.MACOS, onlyTool = "brew")
        assertTrue(ctx.shouldRun("brew"))
        assertFalse(ctx.shouldRun("npm"))
    }

    @Test
    fun `toolPresent reads from toolsPresent map`() {
        val ctx = RunContext()
        ctx.toolsPresent = mapOf("brew" to true, "nonexistent-tool" to false)
        assertTrue(ctx.toolPresent("brew"))
        assertFalse(ctx.toolPresent("nonexistent-tool"))
    }

    @Test
    fun `runCaptured enforces timeout while the process is still writing`() {
        val ctx = RunContext(dryRun = true)
        val start = System.currentTimeMillis()
        val result = ctx.runCaptured("sh", "-c", "echo started; sleep 30", timeoutSeconds = 1, stream = true)
        assertEquals(124, result.exitCode)
        assertEquals("started\nWarning: 'sh' timed out after 1s — process killed\n", result.output)
        assertTrue(System.currentTimeMillis() - start < 10_000, "timeout must not wait for the process to exit")
    }

    @Test
    fun `npm missing without brew is a summary warning, not a silent skip`() {
        val ctx = RunContext(dryRun = true)
        ctx.toolsPresent = mapOf("npm" to false)
        ctx.npmUpdateAfterBrewIfMissing(null)
        assertTrue(ctx.summaryWarnings.any { it.startsWith("NPM skipped") })
    }

    @Test
    fun `recheckTool replaces a cached false with the live result`() {
        val ctx = RunContext(dryRun = true)
        ctx.toolsPresent = mapOf("sh" to false)
        assertTrue(ctx.recheckTool("sh"))
        assertTrue(ctx.toolPresent("sh"))
    }

    @Test
    fun `concurrent recheckTool calls keep every result`() {
        val ctx = RunContext(dryRun = true)
        val tools = listOf("sh", "ls", "cat", "echo", "env", "pwd", "date", "uname")
        ctx.toolsPresent = tools.associateWith { false }
        val pool = Executors.newFixedThreadPool(tools.size)
        try {
            CompletableFuture.allOf(*tools.map { CompletableFuture.runAsync({ ctx.recheckTool(it) }, pool) }.toTypedArray()).join()
        } finally {
            pool.shutdown()
        }
        assertEquals(tools.associateWith { true }, ctx.toolsPresent)
    }

    @Test
    fun `timeout sends SIGTERM before SIGKILL so the process can clean up`() {
        val marker = File.createTempFile("uplink-sigterm", ".txt").apply { delete() }
        val ctx = RunContext(dryRun = true)
        val result = ctx.runCaptured("sh", "-c", "trap 'touch ${marker.absolutePath}; exit 143' TERM; sleep 30 & wait", timeoutSeconds = 1)
        assertEquals(124, result.exitCode)
        assertTrue(marker.delete(), "the TERM trap must have run")
    }

    @Test
    fun `captureOutput returns null when the timeout fires`() {
        val ctx = RunContext(dryRun = true)
        assertNull(ctx.captureOutput("sh", "-c", "echo started; sleep 30", timeoutSeconds = 1))
    }

    @Test
    fun `a command that cannot start is reported with the Failed to run warning`() {
        val ctx = RunContext(dryRun = true)
        val result = ctx.runCaptured("zzz-nonexistent-cmd-xxx")
        assertEquals(1, result.exitCode)
        assertTrue(result.output.startsWith("Warning: Failed to run 'zzz-nonexistent-cmd-xxx'"))
        assertTrue(result.output.endsWith("\n"), "the next buffered line must not stick to the warning")
    }

    @Test
    fun `a task deferred until another is done does not count the wait in its Timings entry`() {
        val ctx = RunContext(dryRun = true)
        val pool = Executors.newCachedThreadPool()
        try {
            val first = CompletableFuture.runAsync({ Thread.sleep(1_000) }, pool)
            ctx.launchAsync("second", pool.after(first)) {}.join()
            assertTrue(first.isDone)
            assertTrue(ctx.taskDurations.getValue("second") < 500, "Timings must not include the wait")
        } finally {
            pool.shutdown()
        }
    }

    // -------------------------------------------------------------------------
    // Near-timeout warning (MARSTECH-989)
    // -------------------------------------------------------------------------

    private val brewFormula = "brew upgrade --formula"

    @Test
    fun `nearTimeoutWarning reports a command at 90 percent of its timeout or more`() {
        assertEquals(
            "'brew upgrade --formula' took 235m 48s of its 240m 0s timeout (98%)",
            nearTimeoutWarning(brewFormula, elapsedMs = 235 * 60_000L + 48_000, timeoutSeconds = 240 * 60L, exitCode = 0),
        )
        assertNotNull(nearTimeoutWarning(brewFormula, elapsedMs = 90_000, timeoutSeconds = 100, exitCode = 1))
    }

    @Test
    fun `nearTimeoutWarning stays silent below 90 percent, on a real timeout, without a timeout and under a minute`() {
        assertNull(nearTimeoutWarning(brewFormula, elapsedMs = 89_000, timeoutSeconds = 100, exitCode = 0))
        assertNull(nearTimeoutWarning("gh release view", elapsedMs = 9_500, timeoutSeconds = 10, exitCode = 0))
        assertNull(nearTimeoutWarning(brewFormula, elapsedMs = 100_000, timeoutSeconds = 100, exitCode = 124))
        assertNull(nearTimeoutWarning(brewFormula, elapsedMs = 100_000, timeoutSeconds = null, exitCode = 0))
    }

    @Test
    fun `commandLabel drops the env prefix and keeps three words`() {
        assertEquals(
            "brew upgrade --cask",
            commandLabel(listOf("env", "HOMEBREW_NO_SUDO=1", "brew", "upgrade", "--cask", "--greedy", "proton-mail")),
        )
    }

    @Test
    fun `warnNearTimeout adds the warning to the summary`() {
        val ctx = RunContext(processRunner = FakeProcessRunner())
        ctx.warnNearTimeout("brew upgrade (formulae + casks)", System.nanoTime() - 95_000_000_000L, timeoutSeconds = 100, exitCode = 0)
        assertEquals(1, ctx.summaryWarnings.size)
        assertTrue(ctx.summaryWarnings[0].startsWith("'brew upgrade (formulae + casks)' took 1m 35s"), ctx.summaryWarnings[0])
    }

    @Test
    fun `runCaptured adds no warning for a fast command`() {
        val ctx = RunContext(processRunner = FakeProcessRunner())
        ctx.runCaptured("mas", "upgrade", timeoutSeconds = 600)
        assertTrue(ctx.summaryWarnings.isEmpty())
    }
}
