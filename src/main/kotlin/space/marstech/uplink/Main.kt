package space.marstech.uplink

import org.fusesource.jansi.AnsiConsole
import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Option
import space.marstech.uplink.Colors.BOLD
import space.marstech.uplink.Colors.CYAN
import space.marstech.uplink.Colors.GREEN
import space.marstech.uplink.Colors.RESET
import space.marstech.uplink.Colors.YELLOW
import space.marstech.uplink.updaters.brewUpdate
import space.marstech.uplink.updaters.cargoUpdateAfterBrewIfMissing
import space.marstech.uplink.updaters.codexUpdate
import space.marstech.uplink.updaters.ghExtUpdate
import space.marstech.uplink.updaters.macosUpdate
import space.marstech.uplink.updaters.masUpdate
import space.marstech.uplink.updaters.npmUpdateAfterBrewIfMissing
import space.marstech.uplink.updaters.ohmyzshUpdate
import space.marstech.uplink.updaters.pipUpdate
import space.marstech.uplink.updaters.pipxUpdate
import space.marstech.uplink.updaters.rustupUpdate
import space.marstech.uplink.updaters.sdkmanUpdate
import space.marstech.uplink.updaters.selfUpdate
import space.marstech.uplink.updaters.topgradeUpdate
import space.marstech.uplink.updaters.uvUpdate
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.system.exitProcess

@Command(
    name = "marstech-uplink",
    description = ["Updates all development tools, packages, and system software on macOS and Linux."],
    mixinStandardHelpOptions = true,
    versionProvider = UplinkVersionProvider::class,
    footer = [
        "",
        "Examples:",
        "  marstech-uplink",
        "  marstech-uplink --dry-run",
        "  marstech-uplink --only brew",
        "  marstech-uplink --backup-only",
        "  marstech-uplink --config ~/myteam/uplink.toml",
        "",
        "Log file: marstech-uplink-YYYY-MM-DD.log in",
        "  macOS: ~/Library/Logs/marstech/marstech-uplink/",
        "  Linux: ~/.local/state/marstech-uplink/",
    ]
)
class MacUpdateCommand : Callable<Int> {

    @Option(names = ["-n", "--dry-run"], description = ["Preview actions without executing them"])
    var dryRun = false

    @Option(
        names = ["--backup-only"],
        description = ["Only backup shell configs and KeeWeb database, skip all updates"]
    )
    var backupOnly = false

    @Option(
        names = ["--only"],
        completionCandidates = SelectableToolNames::class,
        description = ["Run a single updater. Valid: \${COMPLETION-CANDIDATES}"]
    )
    var onlyTool: String? = null

    @Option(
        names = ["--config"],
        description = ["Path to a custom config file (overrides the default location)"]
    )
    var configPath: String? = null

    override fun call(): Int {
        // Must be set before any Config lazy val is accessed
        configPath?.let { Config.configFileOverride = File(it.expandHome()) }

        val tool = onlyTool?.let { name ->
            Tool.fromName(name)?.takeIf { it in Tool.selectable }?.key ?: run {
                System.err.println("Unknown tool for --only: $name. Valid: ${Tool.selectable.joinToString(", ") { it.key }}")
                return 1
            }
        }

        AnsiConsole.systemInstall()
        return try {
            runUpdate(tool)
        } finally {
            AnsiConsole.systemUninstall()
        }
    }

    private fun runUpdate(normalizedTool: String?): Int {
        val ctx = RunContext(dryRun = dryRun, backupOnly = backupOnly, onlyTool = normalizedTool)
        Config.configWarnings.forEach { ctx.summaryWarnings += "Config: $it" }

        printStartBanner()

        if (ctx.backupOnly) return runBackupOnly(ctx)

        printModeBanners(ctx)

        val executor = Executors.newCachedThreadPool()
        try {
            if (ctx.onlyTool == null) {
                runPreFlight(ctx)
                runBackups(ctx, executor)
            }
            runUpdaters(ctx, executor)
        } finally {
            executor.shutdown()
        }

        ctx.printSummary()
        return if (ctx.summaryFailed.isNotEmpty()) 1 else 0
    }

    private fun printStartBanner() {
        println()
        println("$BOLD$CYAN##############################################$RESET")
        println("$BOLD$CYAN  marstech-uplink — ${Os.current.label} System Update Script $RESET")
        println("$BOLD$CYAN  Started : ${Config.dateStr}                $RESET")
        println("$BOLD$CYAN  Host    : ${Config.cachedDeviceName}       $RESET")
        println("$BOLD$CYAN##############################################$RESET")
        println()

        if (Config.configWasCreated) {
            println("$YELLOW${BOLD}  ★  Config file created for the first time:$RESET")
            println("$YELLOW     ${Config.configFile.absolutePath}$RESET")
            println("$YELLOW     Edit it to customise paths and retention settings.$RESET")
        } else {
            println("$CYAN  Config : ${Config.configFile.absolutePath}$RESET")
        }
        println("$CYAN  Log    : ${Config.logFile.absolutePath}$RESET")
        Config.configWarnings.forEach { println("$YELLOW  Config warning: $it$RESET") }
        println()

        Config.appendLog("Started: ${Config.dateStr} | Host: ${Config.cachedDeviceName}\n")
        Config.appendLog("Config:  ${Config.configFile.absolutePath} (created=${Config.configWasCreated})\n")
        Config.configWarnings.forEach { Config.appendLog("Config warning: $it\n") }
    }

    @Suppress("SameReturnValue")
    private fun runBackupOnly(ctx: RunContext): Int {
        ctx.backupShellConfigs()
        ctx.backupKeewebDb()
        val elapsed = formatElapsed(System.currentTimeMillis() - ctx.startTimeMs)
        println()
        println("$BOLD===============================================$RESET")
        println("${GREEN}${BOLD}  marstech-uplink BACKUP-ONLY COMPLETED       $RESET")
        println("$BOLD  Finished in $elapsed$RESET")
        println("$BOLD===============================================$RESET")
        println()
        // Stable marker (log readers grep it); the duration goes on its own line.
        Config.appendLog("\n=== BACKUP-ONLY${if (ctx.dryRun) " (DRY-RUN)" else ""} COMPLETED ===\nFinished in $elapsed\n")
        return 0
    }

    private fun printModeBanners(ctx: RunContext) {
        if (ctx.dryRun) {
            println()
            println("$BOLD===============================================$RESET")
            println("${YELLOW}${BOLD}           DRY-RUN MODE ENABLED              $RESET")
            println("$YELLOW  No changes will be made to your system     $RESET")
            println("$BOLD===============================================$RESET")
            println()
        }
        if (ctx.onlyTool != null) {
            println()
            println("$BOLD===============================================$RESET")
            println("${CYAN}${BOLD}  Running only: ${ctx.onlyTool}$RESET")
            println("$BOLD===============================================$RESET")
            println()
        }
    }

    private fun runPreFlight(ctx: RunContext) {
        if (ctx.os != Os.MACOS) return // Touch ID is the only check so far
        phaseHeader(0, "Pre-flight checks")
        ctx.checkTouchIdSudo()
    }

    private fun runBackups(ctx: RunContext, executor: Executor) {
        phaseHeader(1, "Backups")
        val futures = buildList {
            if (Config.appConfig.tools.backupShells)
                add(ctx.launchAsync("backup-shells", executor, ctx::backupShellConfigs))
            else
                ctx.summarySkipped += "Shell config backup (disabled in config)"

            if (Config.appConfig.tools.backupKeeweb)
                add(ctx.launchAsync("backup-keeweb", executor, ctx::backupKeewebDb))
            else
                ctx.summarySkipped += "KeeWeb backup (disabled in config)"
        }
        CompletableFuture.allOf(*futures.toTypedArray()).join()
    }

    private fun runUpdaters(ctx: RunContext, executor: Executor) {
        phaseHeader(2, "Updates")
        ctx.toolsPresent = buildToolsPresent()
        val presentTools = ctx.toolsPresent.filter { it.value }.keys
        println("${CYAN}Tools detected: ${presentTools.sorted().joinToString(", ")}$RESET")
        Config.appendLog("Tools detected: ${presentTools.sorted().joinToString(", ")}\n")

        CompletableFuture.allOf(*buildUpdateFutures(ctx, executor).toTypedArray()).join()
    }

    private fun buildUpdateFutures(ctx: RunContext, executor: Executor): List<CompletableFuture<Void>> =
        buildList {
            val brewFuture = addBrewAndCodex(ctx, executor)
            // npm always runs after the brew+codex task: a node upgrade relinks the keg and overwrites the npm that
            // `npm install -g npm@latest` just installed (MARSTECH-903), and an unlinked keg hides npm from the
            // early probe (MARSTECH-747). The npm task starts only once brew is done, so it parks no thread and
            // its Timings entry measures npm, not the wait.
            val npmExecutor = if (brewFuture != null) executor.after(brewFuture) else executor
            // cargo waits only when missing at probe time: brew may relink the rust keg (MARSTECH-793).
            val cargoExecutor = if (brewFuture != null && !ctx.toolPresent("cargo")) executor.after(brewFuture) else executor
            launchIf(ctx, Tool.TOPGRADE, executor) { ctx.topgradeUpdate() }
            launchIf(ctx, Tool.SDKMAN,  executor, ctx::sdkmanUpdate)
            launchIf(ctx, Tool.UV,      executor, ctx::uvUpdate)
            launchIf(ctx, Tool.NPM,     npmExecutor) { ctx.npmUpdateAfterBrewIfMissing(brewFuture) }
            launchIf(ctx, Tool.RUSTUP,  executor, ctx::rustupUpdate)
            launchIf(ctx, Tool.CARGO,   cargoExecutor) { ctx.cargoUpdateAfterBrewIfMissing(brewFuture) }
            launchIf(ctx, Tool.PIPX,    executor, ctx::pipxUpdate)
            launchIf(ctx, Tool.PIP,     executor, ctx::pipUpdate)
            launchIf(ctx, Tool.GH,      executor, ctx::ghExtUpdate)
            launchIf(ctx, Tool.MACOS,   executor) {
                if (ctx.toolPresent("softwareupdate")) ctx.macosUpdate()
                else {
                    ctx.bufPrint("softwareupdate not found, skipping macOS update")
                    ctx.summarySkipped += "macOS update (softwareupdate not available)"
                }
            }
            launchIf(ctx, Tool.MAS,     executor) {
                if (ctx.toolPresent("mas")) ctx.masUpdate()
                else {
                    ctx.bufPrint("mas not found, skipping")
                    ctx.summarySkipped += "Mac App Store (mas not installed)"
                }
            }
            launchIf(ctx, Tool.OHMYZSH,    executor, ctx::ohmyzshUpdate)
            // selfupdate runs last — avoids replacing the binary while other tasks are in flight
            launchIf(ctx, Tool.SELFUPDATE, executor, ctx::selfUpdate)
            Tool.entries.filter(ctx::runsViaTopgrade).takeIf { it.isNotEmpty() }?.let { tools ->
                ctx.bufPrint("Left to topgrade: ${tools.joinToString(", ") { it.key }}")
            }
        }

    /**
     * Adds the brew+codex future when either tool is requested, and returns it (null otherwise)
     * so tasks depending on brew's side effects can wait for it.
     * Codex is intentionally coupled to brew — it must run after brewUpdate().
     */
    private fun MutableList<CompletableFuture<Void>>.addBrewAndCodex(ctx: RunContext, executor: Executor): CompletableFuture<Void>? {
        if (!ctx.shouldRun("brew") && !ctx.shouldRun("codex")) return null
        return ctx.launchAsync("brew", executor) {
            if (ctx.toolPresent("brew")) {
                if (ctx.shouldRun("brew"))  ctx.brewUpdate()
                if (ctx.shouldRun("codex")) ctx.codexUpdate()
            } else {
                if (ctx.shouldRun("brew")) {
                    ctx.bufPrint("Homebrew not found, skipping")
                    ctx.summarySkipped += "Homebrew (not installed)"
                }
                if (ctx.shouldRun("codex")) {
                    ctx.bufPrint("Codex CLI skipped (brew not installed)")
                    ctx.summarySkipped += "Codex CLI (brew not installed)"
                }
            }
        }.also { add(it) }
    }

    /** Conditionally launches [block] as an async task when [tool] should run.
     *  When the tool is disabled in config, records a skip entry with a hint on how to re-enable it. */
    private fun MutableList<CompletableFuture<Void>>.launchIf(
        ctx: RunContext,
        tool: Tool,
        executor: Executor,
        block: () -> Unit,
    ) {
        when {
            ctx.os !in tool.os || ctx.runsViaTopgrade(tool) -> Unit
            ctx.shouldRun(tool.key) -> add(ctx.launchAsync(tool.key, executor, block))
            ctx.onlyTool == null && !Config.appConfig.tools.isEnabled(tool) ->
                ctx.summarySkipped += "${tool.key} (disabled in config — set ${tool.key} = true in [tools] to re-enable)"
        }
    }
}

/** Feeds `--version` from [Config.UPLINK_VERSION]. */
class UplinkVersionProvider : CommandLine.IVersionProvider {
    override fun getVersion(): Array<String> = arrayOf("marstech-uplink ${Config.UPLINK_VERSION}")
}

/**
 * Submits a block to an executor as a CompletableFuture.
 * Initializes a per-task output buffer, flushes it atomically on completion.
 * Logs task start and elapsed time directly to the log file (not buffered) so
 * slow or hanging tools are immediately visible in real-time log tailing.
 * Exceptions are caught and recorded instead of crashing the whole run.
 */
fun RunContext.launchAsync(
    label: String,
    executor: Executor,
    block: () -> Unit,
): CompletableFuture<Void> = CompletableFuture.runAsync({
    val taskStart = System.currentTimeMillis()
    Config.logLine(label, "▶ started")
    initTaskBuffer(label)
    try {
        block()
    } catch (e: Exception) {
        bufPrint("Error in $label: ${e.message}")
        summaryFailed += "$label (unexpected error)"
    } finally {
        val elapsedMs = System.currentTimeMillis() - taskStart
        val elapsed = formatElapsed(elapsedMs)
        taskDurations[label] = elapsedMs
        Config.logLine(label, "■ finished in $elapsed")
        flushTaskBuffer()
        clearTaskBuffer()
    }
}, executor)

/** Runs each task on this executor, but only once [dependency] has completed (successfully or not). */
internal fun Executor.after(dependency: CompletableFuture<Void>): Executor =
    Executor { task -> dependency.whenCompleteAsync({ _, _ -> task.run() }, this@after) }

fun main(args: Array<String>): Unit = CommandLine(MacUpdateCommand()).execute(*args).run {
    exitProcess(this)
}