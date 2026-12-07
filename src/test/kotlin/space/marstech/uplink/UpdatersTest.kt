package space.marstech.uplink

import space.marstech.uplink.updaters.*

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

private const val SUDO_HINT = " — needs sudo: add it to exclude_casks in config.toml or upgrade it by hand"

/**
 * Smoke-level tests for all updater functions.
 * Updaters are called in dry-run mode with toolsPresent pre-populated and a
 * [FakeProcessRunner] injected, so no real process is executed (unlisted tools are absent). Each test verifies that the function produces
 * exactly one entry in either summaryUpdated or summarySkipped.
 */
class UpdatersTest {

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun dryCtx(vararg tools: Pair<String, Boolean>) = RunContext(dryRun = true, processRunner = FakeProcessRunner()).also { ctx ->
        ctx.toolsPresent = mapOf(*tools)
    }

    // -------------------------------------------------------------------------
    // brewUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `brewUpdate in dry-run adds Homebrew to summaryUpdated`() {
        val ctx = dryCtx("brew" to true)
        ctx.brewUpdate()
        assertTrue(ctx.summaryUpdated.contains("Homebrew"))
    }

    @Test
    fun `brewUpdate warns once on the shared formulae and casks budget (MARSTECH-989)`() {
        val budgetNanos = Config.appConfig.brew.upgradeTimeoutMinutes * 60_000_000_000L
        val now = java.util.concurrent.atomic.AtomicLong(0)
        // Formulae take 50% of the budget, casks 42% (84% of what is left): each alone stays under 90%, both together 92%
        val runner = ProcessRunner { cmd, _, _ ->
            when {
                cmd.take(3) == listOf("brew", "upgrade", "--formula") -> now.addAndGet(budgetNanos / 2)
                "--cask" in cmd && "upgrade" in cmd -> now.addAndGet(budgetNanos * 42 / 100)
            }
            ProcessResult(if (cmd.size == 2 && cmd[0] == "which") 1 else 0, "")
        }
        val ctx = RunContext(processRunner = runner, nanoClock = { now.get() })
        ctx.toolsPresent = mapOf("brew" to true)
        ctx.brewUpdate()
        val nearTimeout = ctx.summaryWarnings.filter { "timeout (" in it }
        assertEquals(1, nearTimeout.size, ctx.summaryWarnings.toString())
        assertTrue(nearTimeout[0].startsWith("'brew upgrade (formulae + casks)' took "), nearTimeout[0])
        assertTrue(nearTimeout[0].endsWith("(92%)"), nearTimeout[0])
    }

    // -------------------------------------------------------------------------
    // codexUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `codexUpdate in dry-run adds Codex CLI to summaryUpdated when present`() {
        val ctx = dryCtx("codex" to true)
        ctx.codexUpdate()
        assertTrue(ctx.summaryUpdated.any { it.contains("Codex") })
    }

    @Test
    fun `codexUpdate skips when codex not installed`() {
        val ctx = dryCtx("codex" to false)
        ctx.codexUpdate()
        assertTrue(ctx.summarySkipped.any { it.contains("Codex") })
    }

    // -------------------------------------------------------------------------
    // sdkmanUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `sdkmanUpdate in dry-run produces a summary entry`() {
        val ctx = dryCtx()
        ctx.sdkmanUpdate()
        val handled = ctx.summaryUpdated.any { it.contains("SDKMAN") } ||
                      ctx.summarySkipped.any { it.contains("SDKMAN") }
        assertTrue(handled, "Expected SDKMAN summary entry")
    }

    @Test
    fun `sdkmanUpdate surfaces a Stop! line as a warning, not Updated (MARSTECH-944)`() {
        // Writes a fake sdkman-init.sh: only under surefire's HOME, never the real ~/.sdkman (IDE run)
        org.junit.jupiter.api.Assumptions.assumeTrue(Config.HOME.contains("/target/test-home"))
        val init = java.io.File(Config.HOME, ".sdkman/bin/sdkman-init.sh").apply { parentFile.mkdirs(); writeText("") }
        try {
            // Real SDKMAN output is coloured (__sdkman_echo_red), even with no TTY
            val stop = "java (local: 21.0.13.0+9-tem, 25.0.5.0+8-tem; default: 25.0.5.1+2-tem)\n" +
                "\u001B[1;31mStop! java 25.0.5.1+2-tem is not available. Possible causes:\u001B[0m\n" +
                "\u001B[1;31m * java binaries are incompatible with your platform\u001B[0m\n"
            val ctx = RunContext(processRunner = FakeProcessRunner(responses = listOf(listOf("zsh") to ProcessResult(0, stop))))
            ctx.toolsPresent = mapOf("zsh" to true)
            ctx.sdkmanUpdate()
            assertEquals(listOf("SDKMAN: Stop! java 25.0.5.1+2-tem is not available. Possible causes:"), ctx.summaryWarnings.toList())
            assertFalse(ctx.summaryUpdated.contains("SDKMAN"))
        } finally {
            init.delete()
        }
    }

    @Test
    fun `sdkmanUpdate leaves SDKMAN out of Updated when sdk selfupdate fails (MARSTECH-944)`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(Config.HOME.contains("/target/test-home"))
        val init = java.io.File(Config.HOME, ".sdkman/bin/sdkman-init.sh").apply { parentFile.mkdirs(); writeText("") }
        try {
            val selfupdate = listOf("zsh", "-c", """. "${init.path}" && sdk selfupdate""")
            val ctx = RunContext(processRunner = FakeProcessRunner(responses = listOf(selfupdate to ProcessResult(1, ""))))
            ctx.toolsPresent = mapOf("zsh" to true)
            ctx.sdkmanUpdate()
            assertEquals(listOf("sdk selfupdate failed"), ctx.summaryWarnings.toList())
            assertFalse(ctx.summaryUpdated.contains("SDKMAN"))
        } finally {
            init.delete()
        }
    }

    // -------------------------------------------------------------------------
    // npmUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `npmUpdate in dry-run adds NPM to summaryUpdated when node present`() {
        val ctx = dryCtx("node" to true)
        ctx.npmUpdate()
        assertTrue(ctx.summaryUpdated.contains("NPM"))
    }

    @Test
    fun `npmUpdate skips when node not present`() {
        val ctx = dryCtx("node" to false)
        ctx.npmUpdate()
        assertTrue(ctx.summarySkipped.any { it.contains("NPM") })
    }

    // -------------------------------------------------------------------------
    // uvUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `uvUpdate in dry-run adds UV to summaryUpdated when present`() {
        val ctx = dryCtx("uv" to true)
        ctx.uvUpdate()
        assertTrue(ctx.summaryUpdated.contains("UV"))
    }

    @Test
    fun `uvUpdate skips when uv not installed`() {
        val ctx = dryCtx("uv" to false)
        ctx.uvUpdate()
        assertTrue(ctx.summarySkipped.any { it.contains("UV") })
    }

    // -------------------------------------------------------------------------
    // cargoUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `cargoUpdate in dry-run adds Cargo packages to summaryUpdated when cargo present`() {
        val ctx = dryCtx("cargo" to true)
        ctx.cargoUpdate()
        assertTrue(ctx.summaryUpdated.any { it.contains("Cargo") })
    }

    @Test
    fun `cargoUpdate skips when cargo not installed`() {
        val ctx = dryCtx("cargo" to false)
        ctx.cargoUpdate()
        assertTrue(ctx.summarySkipped.any { it.contains("Cargo") })
    }

    // -------------------------------------------------------------------------
    // rustupUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `rustupUpdate in dry-run adds rustup to summaryUpdated when present`() {
        val ctx = dryCtx("rustup" to true)
        ctx.rustupUpdate()
        assertTrue(ctx.summaryUpdated.contains("rustup"))
    }

    @Test
    fun `rustupUpdate skips when rustup not installed`() {
        val ctx = dryCtx("rustup" to false)
        ctx.rustupUpdate()
        assertTrue(ctx.summarySkipped.any { it.contains("rustup") })
    }

    // -------------------------------------------------------------------------
    // pipxUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `pipxUpdate in dry-run adds pipx to summaryUpdated when present`() {
        val ctx = dryCtx("pipx" to true)
        ctx.pipxUpdate()
        assertTrue(ctx.summaryUpdated.contains("pipx"))
    }

    @Test
    fun `pipxUpdate skips when pipx not installed`() {
        val ctx = dryCtx("pipx" to false)
        ctx.pipxUpdate()
        assertTrue(ctx.summarySkipped.any { it.contains("pipx") })
    }

    // Fixtures built from pipx's own messages (upgrade.py, 1.8.0 and 1.19.3): success messages are
    // wrapped over two lines, each failed package's error is printed bare before the closing line.
    private val pipxFailure18 = """
        |upgraded package black from 24.1.0 to
        |24.2.0 (location: /Users/u/.local/pipx/venvs/black)
        |Error: the python interpreter /usr/local/opt/python@3.12/bin/python3.12 no longer exists
        |The following package(s) failed to upgrade: fastapi
        |""".trimMargin()

    @Test
    fun `parsePipxUpgradeFailure names the package and the first error line (MARSTECH-989)`() {
        assertEquals(
            "fastapi (Error: the python interpreter /usr/local/opt/python@3.12/bin/python3.12 no longer exists)",
            parsePipxUpgradeFailure(pipxFailure18),
        )
    }

    @Test
    fun `parsePipxUpgradeFailure lists several packages and skips the no-upgrade line of pipx 1_19`() {
        val output = "\u001B[31mfastapi: dependency resolution failed\u001B[0m\n" +
            "No packages upgraded after running 'pipx upgrade-all' \uD83D\uDE34\n" +
            "The following package(s) failed to upgrade: fastapi,httpie\n"
        assertEquals("fastapi, httpie (fastapi: dependency resolution failed)", parsePipxUpgradeFailure(output))
    }

    @Test
    fun `parsePipxUpgradeFailure keeps the packages when no error line precedes them`() {
        assertEquals("fastapi", parsePipxUpgradeFailure("The following package(s) failed to upgrade: fastapi\n"))
    }

    @Test
    fun `parsePipxUpgradeFailure returns null on unknown output`() {
        assertNull(parsePipxUpgradeFailure("boom\nsomething went wrong\n"))
    }

    @Test
    fun `parsePipxUpgradeFailure joins a package list wrapped by pipx 1_8`() {
        // textwrap breaks the comma-joined list (one long word) at the width, mid-name included
        val output = "The following package(s) failed to upgrade: fastapi,httpie,black,ruff,mypy,poe\ntry,pre-commit,tox\n"
        assertEquals("fastapi, httpie, black, ruff, mypy, poetry, pre-commit, tox", parsePipxUpgradeFailure(output))
    }

    @Test
    fun `parsePipxUpgradeFailure ignores stdout messages flushed after the closing line`() {
        // stdout is block-buffered without a TTY: the success messages can land after stderr's closing line
        val output = "fastapi: dependency resolution failed\n" +
            "The following package(s) failed to upgrade: fastapi\n" +
            "upgraded package black from 24.1.0 to 24.2.0 (location:\n" +
            "/Users/u/.local/pipx/venvs/black)\n"
        assertEquals("fastapi (fastapi: dependency resolution failed)", parsePipxUpgradeFailure(output))
        // A late wrapped path, no space in it, is not a package name either
        assertEquals(
            "fastapi",
            parsePipxUpgradeFailure("The following package(s) failed to upgrade: fastapi\n/Users/u/.local/pipx/venvs/black)\n"),
        )
    }

    @Test
    fun `parsePipxUpgradeFailure falls back to pipx 1_19's invalid interpreter line`() {
        val output = "Not upgrading \u001B[1;31mfastapi\u001B[0m. It has an invalid python interpreter " +
            "/usr/local/opt/python@3.12/bin/python3.12.\n"
        assertEquals(
            "Not upgrading fastapi. It has an invalid python interpreter /usr/local/opt/python@3.12/bin/python3.12.",
            parsePipxUpgradeFailure(output),
        )
    }

    @Test
    fun `parsePipxUpgradeFailure falls back to the exception line of a traceback`() {
        val output = """
            |Traceback (most recent call last):
            |  File "/usr/local/bin/pipx", line 8, in <module>
            |    sys.exit(cli())
            |FileNotFoundError: [Errno 2] No such file or directory: '/Users/u/.local/pipx/venvs/fastapi/bin/python'
            |""".trimMargin()
        assertEquals(
            "FileNotFoundError: [Errno 2] No such file or directory: '/Users/u/.local/pipx/venvs/fastapi/bin/python'",
            parsePipxUpgradeFailure(output),
        )
    }

    @Test
    fun `pipxUpdate puts the failure cause in the summary warning (MARSTECH-989)`() {
        val ctx = RunContext(processRunner = FakeProcessRunner(responses = listOf(listOf("env", "PYTHONUNBUFFERED=1", "pipx") to ProcessResult(1, pipxFailure18))))
        ctx.toolsPresent = mapOf("pipx" to true)
        ctx.pipxUpdate()
        assertEquals(
            listOf("pipx upgrade-all failed: fastapi (Error: the python interpreter /usr/local/opt/python@3.12/bin/python3.12 no longer exists)"),
            ctx.summaryWarnings.toList(),
        )
        assertFalse(ctx.summaryUpdated.contains("pipx"))
    }

    @Test
    fun `pipxUpdate keeps the plain warning when the output is unknown`() {
        val ctx = RunContext(processRunner = FakeProcessRunner(responses = listOf(listOf("env", "PYTHONUNBUFFERED=1", "pipx") to ProcessResult(1, "boom\n"))))
        ctx.toolsPresent = mapOf("pipx" to true)
        ctx.pipxUpdate()
        assertEquals(listOf("pipx upgrade-all failed"), ctx.summaryWarnings.toList())
    }

    // -------------------------------------------------------------------------
    // ghExtUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `ghExtUpdate in dry-run adds gh extensions to summaryUpdated when present`() {
        val ctx = dryCtx("gh" to true)
        ctx.ghExtUpdate()
        assertTrue(ctx.summaryUpdated.any { it.contains("gh") })
    }

    @Test
    fun `ghExtUpdate skips when gh not installed`() {
        val ctx = dryCtx("gh" to false)
        ctx.ghExtUpdate()
        assertTrue(ctx.summarySkipped.any { it.contains("gh") })
    }

    // -------------------------------------------------------------------------
    // macosUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `macosUpdate in dry-run adds macOS to summaryUpdated`() {
        val ctx = dryCtx()
        ctx.macosUpdate()
        assertTrue(ctx.summaryUpdated.contains("macOS"))
    }

    // -------------------------------------------------------------------------
    // masUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `masUpdate in dry-run adds Mac App Store to summaryUpdated`() {
        val ctx = dryCtx()
        ctx.masUpdate()
        assertTrue(ctx.summaryUpdated.contains("Mac App Store"))
    }

    // -------------------------------------------------------------------------
    // ohmyzshUpdate
    // -------------------------------------------------------------------------

    @Test
    fun `ohmyzshUpdate in dry-run produces a summary entry`() {
        val ctx = dryCtx("omz" to true)
        ctx.ohmyzshUpdate()
        val handled = ctx.summaryUpdated.any { it.contains("Oh My Zsh") } ||
                      ctx.summarySkipped.any { it.contains("Oh My Zsh") }
        assertTrue(handled, "Expected Oh My Zsh summary entry")
    }

    // -------------------------------------------------------------------------
    // parseBrewFailedCasks (jalon 25 — internal, unit-testable)
    // -------------------------------------------------------------------------

    @Test
    fun `parseBrewFailedCasks extracts cask names from Problems block`() {
        val output = """
            Some packages upgraded successfully.
            Error: Problems with multiple casks:
            docker-desktop: It seems there is already an App at '/Applications/Docker.app'.
            another-cask: Failed to install
        """.trimIndent()
        val result = parseBrewFailedCasks(output)
        assertTrue(result.contains("docker-desktop"), "Expected docker-desktop in $result")
        assertTrue(result.contains("another-cask"), "Expected another-cask in $result")
    }

    @Test
    fun `brewSurfacePostInstallFailures keeps the cause printed after Here's the output (MARSTECH-874)`() {
        val ctx = dryCtx()
        ctx.brewSurfacePostInstallFailures("""
            Error: proton-mail: Failure while executing; `/usr/bin/sudo -E -- /bin/rm` exited with 1. Here's the output:
            sudo: a terminal is required to read the password
            sudo: a password is required
            ==> Purging files for version 1.16.0 of Cask proton-mail
            Error: podman: An unsatisfied requirement failed this build.
            sudo: unrelated line
        """.trimIndent())
        assertEquals(listOf(
            "brew: 'proton-mail' failed — Failure while executing; `/usr/bin/sudo -E -- /bin/rm` exited with 1. Here's the output: " +
                "sudo: a terminal is required to read the password / sudo: a password is required" + SUDO_HINT,
            "brew: 'podman' failed — An unsatisfied requirement failed this build.",
        ), ctx.summaryWarnings.toList())
    }

    @Test
    fun `brewSurfacePostInstallFailures points a HOMEBREW_NO_SUDO failure to exclude_casks (MARSTECH-884)`() {
        val ctx = dryCtx()
        ctx.brewSurfacePostInstallFailures("""
            Error: proton-mail: Failure while executing; `/bin/rm -r -f -- /Applications/Proton Mail Uninstaller.app` exited with 1. Here's the output:
            sudo is disabled by HOMEBREW_NO_SUDO.
        """.trimIndent())
        assertEquals(listOf(
            "brew: 'proton-mail' failed — Failure while executing; `/bin/rm -r -f -- /Applications/Proton Mail Uninstaller.app` " +
                "exited with 1. Here's the output: sudo is disabled by HOMEBREW_NO_SUDO." + SUDO_HINT,
        ), ctx.summaryWarnings.toList())
    }

    @Test
    fun `brewSurfacePostInstallFailures hints a one-line pkg sudo error, not a pseudo word (MARSTECH-884)`() {
        val ctx = dryCtx()
        ctx.brewSurfacePostInstallFailures("""
            Error: some-pkg: The pkg artifact requires sudo, but HOMEBREW_NO_SUDO is set.
            Error: foo: pseudo-terminal allocation failed
        """.trimIndent())
        assertEquals(listOf(
            "brew: 'some-pkg' failed — The pkg artifact requires sudo, but HOMEBREW_NO_SUDO is set." + SUDO_HINT,
            "brew: 'foo' failed — pseudo-terminal allocation failed",
        ), ctx.summaryWarnings.toList())
    }

    @Test
    fun `parseBrewFailedCasks returns empty list when no Problems block`() {
        val result = parseBrewFailedCasks("brew upgrade --greedy\nAll good.")
        assertTrue(result.isEmpty())
    }

    // -------------------------------------------------------------------------
    // parseBrewCannotUpgradeCasks (jalon 25 — internal, unit-testable)
    // -------------------------------------------------------------------------

    @Test
    fun `parseBrewCannotUpgradeCasks extracts cask name from cannot be upgraded warning`() {
        val output = """
            ==> Upgrading 3 outdated packages:
            Warning: The cask 'docker-desktop' cannot be upgraded as-is
            Some other line
        """.trimIndent()
        val result = parseBrewCannotUpgradeCasks(output)
        assertEquals(listOf("docker-desktop"), result)
    }

    @Test
    fun `parseBrewCannotUpgradeCasks returns empty list when no such warning`() {
        val result = parseBrewCannotUpgradeCasks("==> Upgrading 1 outdated package")
        assertTrue(result.isEmpty())
    }

    // -------------------------------------------------------------------------
    // extractDeprecatedFromDoctorOutput (jalon 27 — internal, unit-testable)
    // -------------------------------------------------------------------------

    @Test
    fun `extractDeprecatedFromDoctorOutput extracts formula and cask names`() {
        val output = """
            Warning: Some installed formulae are deprecated and should be uninstalled.
            Run `brew cleanup` to uninstall these formulae:
            angry-ip-scanner (cask): Deprecated because it has been discontinued upstream!
            python@3.9: Deprecated because it is end-of-life upstream! Use python@3.13 instead.
        """.trimIndent()
        val result = extractDeprecatedFromDoctorOutput(output)
        assertTrue(result.contains("angry-ip-scanner"), "Expected angry-ip-scanner in $result")
        assertTrue(result.contains("python@3.9"), "Expected python@3.9 in $result")
    }

    @Test
    fun `extractDeprecatedFromDoctorOutput returns empty list when no deprecated packages`() {
        val result = extractDeprecatedFromDoctorOutput("Your system is ready to brew.")
        assertTrue(result.isEmpty())
    }

    // -------------------------------------------------------------------------
    // selfUpdate (jalon 29)
    // -------------------------------------------------------------------------

    @Test
    fun `selfUpdate in dry-run adds marstech-uplink to summaryUpdated`() {
        val ctx = dryCtx()
        ctx.selfUpdate()
        assertTrue(ctx.summaryUpdated.any { it.contains("marstech-uplink") })
    }

    // -------------------------------------------------------------------------
    // compareVersions (jalon 29 — internal, unit-testable)
    // -------------------------------------------------------------------------

    @Test
    fun `compareVersions returns positive when a is greater`() {
        assertTrue(compareVersions("1.1.0", "1.0.0") > 0)
        assertTrue(compareVersions("2.0.0", "1.9.9") > 0)
        assertTrue(compareVersions("1.0.1", "1.0.0") > 0)
    }

    @Test
    fun `compareVersions returns negative when a is lesser`() {
        assertTrue(compareVersions("1.0.0", "1.1.0") < 0)
        assertTrue(compareVersions("0.9.9", "1.0.0") < 0)
    }

    @Test
    fun `compareVersions returns zero for equal versions`() {
        assertEquals(0, compareVersions("1.0.0", "1.0.0"))
        assertEquals(0, compareVersions("2.3.4", "2.3.4"))
    }

    @Test
    fun `compareVersions handles different segment counts`() {
        assertTrue(compareVersions("1.1", "1.0.0") > 0)
        assertEquals(0, compareVersions("1.0", "1.0.0"))
    }

    @Test
    fun `a release older than the local snapshot is not offered`() {
        assertTrue(compareVersions("1.0.0", "1.1.0-SNAPSHOT") < 0)
        assertTrue(compareVersions("1.1.0", "1.0.0-SNAPSHOT") > 0)
    }

    @Test
    fun `a release outranks the snapshot of the same number`() {
        assertTrue(compareVersions("1.2.0", "1.2.0-SNAPSHOT") > 0)
        assertTrue(compareVersions("1.2.0-SNAPSHOT", "1.2.0") < 0)
        assertEquals(0, compareVersions("1.2.0-SNAPSHOT", "1.2.0-SNAPSHOT"))
    }

    @Test
    fun `a kept snapshot build is flagged, a release build is not`() {
        assertTrue(snapshotWarning("1.2.0-SNAPSHOT", "1.1.2")!!.contains("1.2.0-SNAPSHOT"))
        assertEquals(null, snapshotWarning("1.1.2", "1.1.2"))
    }

    // -------------------------------------------------------------------------
    // brew cask exclusions (MARSTECH-782)
    // -------------------------------------------------------------------------

    @Test
    fun `partitionExcludedCasks splits excluded casks and drops brew notices`() {
        val output = """
            Warning: You are using macOS on Intel x86_64.
            We do not provide support for this platform (as-of September 2026, announced August 2025).
              https://docs.brew.sh/Support-Tiers#tier-3
            docker-desktop
            zed
            homebrew/cask/tailscale-app
        """.trimIndent()
        val (skipped, toUpgrade) = partitionExcludedCasks(output, listOf("docker-desktop", "tailscale-app"))
        assertEquals(listOf("docker-desktop", "homebrew/cask/tailscale-app"), skipped)
        assertEquals(listOf("zed"), toUpgrade)
    }

    @Test
    fun `cltWarningDedup keeps only the first Command Line Tools block`() {
        val block = """
            Warning: A newer Command Line Tools release is available.
            Update them from Software Update in System Settings.

              sudo xcode-select --install
            You should download the Command Line Tools for Xcode 26.3.
        """.trimIndent()
        val output = "==> Upgrading a\n$block\n==> Upgrading b\n$block\ndone b\n==> Upgrading c\n" +
            "Warning: A newer Command Line Tools release is available.\nreworded tail\n==> Upgrading d"
        val filter = cltWarningDedup()
        val kept = output.lines().filter(filter)
        assertEquals(listOf("==> Upgrading a") + block.lines() + listOf("==> Upgrading b", "done b", "==> Upgrading c", "==> Upgrading d"), kept)
    }

    @Test
    fun `cltWarningDedup drops the brew doctor repeat but keeps the warnings after it`() {
        val block = "Warning: A newer Command Line Tools release is available.\n" +
            "  sudo xcode-select --install\nYou should download the Command Line Tools for Xcode 26.3."
        val filter = cltWarningDedup()
        assertEquals(listOf("==> Upgrading a") + block.lines(), "==> Upgrading a\n$block".lines().filter(filter))
        val doctor = "Please note\n\n$block\n\nWarning: You are using macOS on Intel x86_64.\nend"
        assertEquals(listOf("Please note", "", "", "Warning: You are using macOS on Intel x86_64.", "end"), doctor.lines().filter(filter))
    }

    @Test
    fun `lastBrewStep returns the package brew was on when killed`() {
        val output = """
            ==> Upgrading 3 outdated packages:
            ==> Upgrading xorgproto
            ==> Installing xorgproto dependency: util-macros
            ==> Upgrading docker-desktop
              4.93.0,240920 -> 4.94.0,241994
            ==> Removing launchctl service com.docker.helper
        """.trimIndent()
        assertEquals("docker-desktop", lastBrewStep(output))
        assertNull(lastBrewStep("==> Upgrading 3 outdated packages:"))
        assertEquals("1password", lastBrewStep("==> Upgrading 1password"))
    }

    @Test
    fun `parseBrewPinBlocked names the pins and the formulae they block`() {
        val output = """
            Error: You must `brew unpin libssh2` as installing curl requires the latest version of pinned dependencies.
            Error: You must `brew unpin libssh2 libgit2 llvm rust` as installing vim requires the latest version of pinned dependencies.
            Error: You must `brew unpin pandoc` as installing yq requires the latest version of pinned dependencies.
            Error: You must `brew unpin libssh2` as installing curl requires the latest version of pinned dependencies.
        """.trimIndent()
        assertEquals(listOf("libssh2", "libgit2", "llvm", "rust", "pandoc") to listOf("curl", "vim", "yq"), parseBrewPinBlocked(output))
        assertNull(parseBrewPinBlocked("==> Upgrading docker-desktop"))
    }
}
