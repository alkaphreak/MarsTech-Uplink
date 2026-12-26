package space.marstech.uplink

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ConfigTest {

    @Test
    fun `opening the log writer keeps what was already in the log file`() {
        Config.logLine("test", "append-check")
        val log = Config.logFile.readText()
        assertTrue(log.contains("--- Run started:"), "the writer must append, not truncate the day's log")
        assertTrue(log.contains("append-check"))
    }

    @Test
    fun `exclude_casks is read as a single-line string array`() {
        val file = java.io.File.createTempFile("uplink-config", ".toml").apply { deleteOnExit() }
        file.writeText("[brew]\nexclude_casks = [\"docker-desktop\", \"protonvpn\"] # sudo prompts\n")
        val (config, _) = AppConfig.loadWithMeta(file)
        assertEquals(listOf("docker-desktop", "protonvpn"), config.brew.excludeCasks)
    }

    @Test
    fun `a quoted value followed by an inline comment loses both`() {
        val file = java.io.File.createTempFile("uplink-config", ".toml").apply { deleteOnExit() }
        file.writeText("[paths]\nlog_dir = \"/tmp/uplink-logs\" # moved\n")
        val (config, _) = AppConfig.loadWithMeta(file)
        assertEquals("/tmp/uplink-logs", config.logDir)
    }

    @Test
    fun `exclude_casks defaults to empty and is injected into an older config`() {
        val file = java.io.File.createTempFile("uplink-config", ".toml").apply { deleteOnExit() }
        file.writeText("[brew]\nupgrade_timeout_minutes = 240\n")
        val (config, _) = AppConfig.loadWithMeta(file, Os.MACOS)
        assertEquals(emptyList<String>(), config.brew.excludeCasks)
        assertTrue(file.readText().contains("exclude_casks = []"))
    }

    @Test
    fun `tests log under target, never to the real log`() {
        assertTrue(Config.logFile.path.contains("/target/test-home/"), "surefire must point HOME at target/test-home")
    }

    @Test
    fun `tools section disables only the tools set to false`() {
        val file = java.io.File.createTempFile("uplink-config", ".toml").apply { deleteOnExit() }
        file.writeText("[tools]\nohmyzsh = false\nbackup_keeweb = false\nbrew = true\n")
        val (config, _) = AppConfig.loadWithMeta(file)
        assertEquals(setOf(Tool.OHMYZSH, Tool.BACKUP_KEEWEB), config.tools.disabled)
        assertFalse(config.tools.isEnabled("ohmyzsh"))
        assertFalse(config.tools.backupKeeweb)
        assertTrue(config.tools.backupShells)
        assertTrue(config.tools.isEnabled("unknown-tool"))
    }

    @Test
    fun `a missing tools key is injected for every Tool of the system, and only those`() {
        Os.entries.forEach { os ->
            val file = java.io.File.createTempFile("uplink-config", ".toml").apply { deleteOnExit() }
            file.writeText("[tools]\nuv = true\n")
            AppConfig.loadWithMeta(file, os)
            val lines = file.readLines()
            Tool.entries.forEach { assertEquals(os in it.os, "${it.key} = true" in lines, "${it.key} on $os") }
            assertEquals(os == Os.MACOS, "[brew]" in lines)
            assertEquals(os == Os.LINUX, "[topgrade]" in lines)
        }
    }

    @Test
    fun `the default config lists every Tool in the tools section`() {
        val dir = java.nio.file.Files.createTempDirectory("uplink-config").toFile().apply { deleteOnExit() }
        val file = java.io.File(dir, "config.toml")
        val (_, created) = AppConfig.loadWithMeta(file)
        assertTrue(created)
        val toolsSection = file.readText().substringAfter("[tools]")
        Tool.supportedOn(Os.current).forEach {
            assertTrue(Regex("(?m)^${it.key}\\s+= true$").containsMatchIn(toolsSection), "missing ${it.key}")
        }
    }

    @Test
    fun `UPLINK_VERSION is the pom version stamped at build time`() {
        val pomVersion = Regex("<artifactId>uplink</artifactId>\\s*<version>([^<]+)</version>")
            .find(java.io.File("pom.xml").readText())!!.groupValues[1]
        assertEquals(pomVersion, Config.UPLINK_VERSION)
        assertNotEquals(Config.DEV_VERSION, Config.UPLINK_VERSION)
    }

    @Test
    fun `--version prints the stamped version`() {
        val provider = UplinkVersionProvider()
        assertArrayEquals(arrayOf("marstech-uplink ${Config.UPLINK_VERSION}"), provider.version)
    }

    @Test
    fun `fromName resolves keys and aliases case-insensitively`() {
        assertEquals(Tool.PIP, Tool.fromName("PIP"))
        assertEquals(Tool.SELFUPDATE, Tool.fromName("self-update"))
        assertEquals(Tool.BACKUP_SHELLS, Tool.fromName("backup-shells"))
        assertNull(Tool.fromName("nope"))
        assertTrue(Tool.PIP in Tool.selectable)
        assertFalse(Tool.BACKUP_KEEWEB in Tool.selectable)
    }

    @Test
    fun `--only accepts pip and rejects backup tasks`() {
        val cmd = picocli.CommandLine(MacUpdateCommand())
        val usage = cmd.usageMessage
        Tool.selectable.forEach { assertTrue(usage.contains(it.key), "help must list ${it.key}") }
        assertEquals(1, cmd.execute("--only", "backup_shells"))
        assertEquals(1, cmd.execute("--only", "nope"))
        val otherSystemTool = Tool.entries.first { Os.current !in it.os }
        assertEquals(1, cmd.execute("--only", otherSystemTool.key), "a tool of another system must not pass as a success")
    }

    private fun load(toml: String): ConfigLoadResult {
        val file = java.io.File.createTempFile("uplink-config", ".toml").apply { deleteOnExit() }
        file.writeText(toml)
        return AppConfig.loadWithMeta(file)
    }

    @Test
    fun `a valid default config produces no warning and is left as written, on every system`() {
        Os.entries.forEach { os ->
            val file = java.io.File.createTempFile("uplink-config", ".toml").apply { delete(); deleteOnExit() }
            assertTrue(AppConfig.loadWithMeta(file, os).created)
            val written = file.readText()
            assertFalse(written.contains("|"), "margin left in the $os config")
            assertEquals(emptyList<String>(), AppConfig.loadWithMeta(file, os).warnings)
            assertEquals(written, file.readText(), "no key should be missing from the $os default config")
        }
    }

    @Test
    fun `the keys of another system are accepted without a warning`() {
        val result = load("[tools]\nbrew = false\ntopgrade = false\n[brew]\nexclude_casks = []\n[topgrade]\ntimeout_minutes = 45\n")
        assertEquals(emptyList<String>(), result.warnings)
        assertEquals(45, result.config.topgrade.timeoutMinutes)
    }

    @Test
    fun `invalid values fall back to the default with a line-numbered warning`() {
        val result = load("[backups]\nlog_retention = 0\nkeeweb_retention = five\n[tools]\nuv = flase\n")
        assertEquals(5, result.config.logRetention)
        assertEquals(5, result.config.keewebRetention)
        assertTrue(result.config.tools.isEnabled(Tool.UV))
        assertEquals(3, result.warnings.size, result.warnings.toString())
        assertTrue(result.warnings[0].contains("line 2") && result.warnings[0].contains("backups.log_retention"))
        assertTrue(result.warnings[2].contains("expected true or false"))
    }

    @Test
    fun `unknown sections, unknown keys and duplicates are reported`() {
        val warnings = load("[tool]\nuv = false\n[tools]\nuvv = false\nnpm = false\nnpm = true\ngarbage\n").warnings
        assertEquals(4, warnings.size, warnings.toString())
        assertTrue(warnings[0].contains("unknown section [tool]"))
        assertTrue(warnings[1].contains("unknown key 'tools.uvv'"))
        assertTrue(warnings[2].contains("duplicate key 'tools.npm'"))
        assertTrue(warnings[3].contains("cannot parse 'garbage'"))
    }

    @Test
    fun `a multi-line array is reported instead of silently dropped`() {
        val warnings = load("[brew]\nexclude_casks = [\n  \"a\",\n]\n").warnings
        assertTrue(warnings.any { it.contains("single-line array") }, warnings.toString())
    }

    @Test
    fun `a hash inside a quoted string is kept`() {
        assertEquals("~/My #1 dir", AppConfig.parseValue("\"~/My #1 dir\" # comment"))
        assertEquals("30", AppConfig.parseValue("30 # minutes"))
    }
}
