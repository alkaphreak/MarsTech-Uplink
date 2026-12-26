package space.marstech.uplink

import space.marstech.uplink.Colors.RESET
import space.marstech.uplink.Colors.YELLOW
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Seam for running external commands. `null` in [RunContext.processRunner] (the default) means real processes;
 * tests inject a fake to run the updaters' real (non dry-run) paths without touching the machine.
 * Implementations return exit code 124 on timeout and may throw when the command cannot be started.
 */
fun interface ProcessRunner {
    fun run(cmd: List<String>, workDir: File?, timeoutSeconds: Long?): ProcessResult
}

/** Checks whether a command is available in PATH. */
fun commandExists(cmd: String): Boolean =
    runCatching { ProcessBuilder("which", cmd).start().waitFor() == 0 }
        .getOrDefault(false)

/**
 * Runs a command. Inside an async task (ThreadLocal buffer set), captures
 * stdout+stderr into the task buffer. On the main thread, inherits IO directly.
 * Returns the process exit code.
 * @param timeoutSeconds if set, kills the process after the given number of seconds and returns exit code 124.
 */
fun RunContext.runProcess(vararg cmd: String, workDir: File? = null, timeoutSeconds: Long? = null): Int = runCatching {
    val buf = taskBuffer.get()
    if (buf != null || processRunner != null) {
        // Streams each line to the log as it arrives; the buffer is flushed at task end anyway.
        val result = runCaptured(*cmd, workDir = workDir, timeoutSeconds = timeoutSeconds, stream = true)
        if (buf != null) buf.append(result.output) else print(result.output)
        return@runCatching result.exitCode
    }
    val proc = ProcessBuilder(*cmd).apply { workDir?.let { directory(it) } }.inheritIO().start()
    if (timeoutSeconds != null) {
        val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            proc.killTree()
            System.err.println("Warning: '${cmd.first()}' timed out after ${timeoutSeconds}s — process killed")
            return@runCatching 124
        }
        proc.exitValue()
    } else {
        proc.waitFor()
    }
}.getOrElse { e ->
    bufPrint("Warning: Failed to run '${cmd.first()}': ${e.message}")
    1
}

/** Runs a command via a shell interpreter. Returns the process exit code. */
fun RunContext.runShell(command: String, shell: String = "zsh", timeoutSeconds: Long? = null): Int =
    runProcess(shell, "-c", command, timeoutSeconds = timeoutSeconds)

/** Runs a command, captures combined stdout+stderr. Returns null on failure, timeout or empty output.
 * @param timeoutSeconds if set, kills the process tree after the given number of seconds.
 */
fun RunContext.captureOutput(vararg cmd: String, timeoutSeconds: Long? = null): String? =
    runCatching { runCapturedOrThrow(cmd, null, timeoutSeconds, stream = false) }.getOrNull()
        ?.takeIf { it.exitCode != 124 }
        ?.output?.trim()?.takeIf { it.isNotEmpty() }

/** Result of a captured process execution. Every line of [output] ends with '\n', synthetic warnings included. */
data class ProcessResult(val exitCode: Int, val output: String)

/** Runs a command, captures output and returns exit code.
 * Output is read on a separate thread so [timeoutSeconds] is enforced even while the process
 * keeps writing (reading to EOF first would block until the process exits on its own).
 * @param timeoutSeconds if set, kills the process tree after the given number of seconds and returns exit code 124.
 * @param stream if true, writes each output line to the log file as it arrives (see [RunContext.logImmediate]);
 *   the caller must then not log [ProcessResult.output] again.
 * @param lineFilter if set, lines it rejects are left out of both the log and [ProcessResult.output].
 * @param checkNearTimeout false when the caller checks a budget shared by several commands itself (brew).
 * @param closeStdin if true, the command reads end-of-file on stdin: a prompt (dpkg conffile) fails at once
 *   instead of waiting for the timeout on a pipe nobody writes to.
 */
fun RunContext.runCaptured(
    vararg cmd: String,
    workDir: File? = null,
    timeoutSeconds: Long? = null,
    stream: Boolean = false,
    lineFilter: ((String) -> Boolean)? = null,
    checkNearTimeout: Boolean = true,
    closeStdin: Boolean = false,
): ProcessResult =
    runCatching { runCapturedOrThrow(cmd, workDir, timeoutSeconds, stream, lineFilter, checkNearTimeout, closeStdin) }.getOrElse { e ->
        // Same wording as runProcess: marstech-uplink-review greps the log for "Warning: Failed to run"
        val msg = "Warning: Failed to run '${cmd.first()}': ${e.message}"
        if (stream) logImmediate(msg)
        ProcessResult(1, "$msg\n")
    }

/** Share of its timeout from which a command that still finished is reported (MARSTECH-989). */
internal const val NEAR_TIMEOUT_RATIO = 0.9

/** Shorter timeouts (network probes of a few seconds) are not checked: a slow but successful probe is noise. */
internal const val NEAR_TIMEOUT_MIN_SECONDS = 60L

/**
 * Summary warning for a command that finished at [NEAR_TIMEOUT_RATIO] of its timeout or later, null otherwise
 * (no timeout, one under [NEAR_TIMEOUT_MIN_SECONDS], or exit 124: the timeout itself is reported by the caller).
 * One more slow run and it is killed.
 */
internal fun nearTimeoutWarning(label: String, elapsedMs: Long, timeoutSeconds: Long?, exitCode: Int): String? {
    if (timeoutSeconds == null || timeoutSeconds < NEAR_TIMEOUT_MIN_SECONDS || exitCode == 124) return null
    val ratio = elapsedMs / (timeoutSeconds * 1_000.0)
    if (ratio < NEAR_TIMEOUT_RATIO) return null
    return "'$label' took ${formatElapsed(elapsedMs)} of its ${formatElapsed(timeoutSeconds * 1_000)} timeout " +
        "(${(ratio * 100).toInt()}%)"
}

/** The command without a leading `env VAR=value` prefix, cut to its first three words (cask lists can be long). */
internal fun commandLabel(cmd: List<String>): String {
    val args = if (cmd.firstOrNull() == "env") cmd.drop(1).dropWhile { '=' in it && !it.startsWith("-") } else cmd
    return args.take(3).joinToString(" ")
}

/** Shared core of [runCaptured] and [captureOutput]; throws when the process cannot be started. */
private fun RunContext.runCapturedOrThrow(
    cmd: Array<out String>,
    workDir: File?,
    timeoutSeconds: Long?,
    stream: Boolean,
    lineFilter: ((String) -> Boolean)? = null,
    checkNearTimeout: Boolean = true,
    closeStdin: Boolean = false,
): ProcessResult {
    val startedAt = nanoClock()
    val result = runCapturedTimed(cmd, workDir, timeoutSeconds, stream, lineFilter, closeStdin)
    if (checkNearTimeout) warnNearTimeout(commandLabel(cmd.toList()), startedAt, timeoutSeconds, result.exitCode)
    return result
}

/** Adds the [nearTimeoutWarning] for a run started at [startedAtNanos] ([RunContext.nanoClock]), if any, to the output and summary. */
internal fun RunContext.warnNearTimeout(label: String, startedAtNanos: Long, timeoutSeconds: Long?, exitCode: Int) {
    nearTimeoutWarning(label, (nanoClock() - startedAtNanos) / 1_000_000, timeoutSeconds, exitCode)?.let {
        bufPrint("${YELLOW}Warning: $it$RESET")
        summaryWarnings += it
    }
}

private fun RunContext.runCapturedTimed(
    cmd: Array<out String>,
    workDir: File?,
    timeoutSeconds: Long?,
    stream: Boolean,
    lineFilter: ((String) -> Boolean)?,
    closeStdin: Boolean,
): ProcessResult {
    processRunner?.let { runner ->
        val result = runner.run(cmd.toList(), workDir, timeoutSeconds).let { r ->
            if (lineFilter == null) r
            else r.copy(output = r.output.split('\n').dropLast(1).filter(lineFilter).joinToString("") { "$it\n" })
        }
        if (stream) result.output.lineSequence().filter { it.isNotEmpty() }.forEach { logImmediate(it) }
        return result
    }
    val proc = ProcessBuilder(*cmd)
        .redirectErrorStream(true)
        .apply { workDir?.let { directory(it) } }
        .apply { if (closeStdin) redirectInput(File("/dev/null")) }
        .start()
    val label = threadLabel.get() ?: "main"
    val out = StringBuffer()
    val reader = thread(isDaemon = true, name = "uplink-reader-${cmd.first()}") {
        val _ = runCatching {
            proc.inputStream.bufferedReader().forEachLine { line ->
                if (lineFilter?.invoke(line) == false) return@forEachLine
                out.append(line).append('\n')
                if (stream) Config.logLine(label, line)
            }
        }
    }
    if (timeoutSeconds != null && !proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
        proc.killTree()
        reader.join(5_000)
        val msg = "Warning: '${cmd.first()}' timed out after ${timeoutSeconds}s — process killed"
        if (stream) Config.logLine(label, msg)
        return ProcessResult(124, "$out$msg\n")
    }
    val exit = proc.waitFor()
    reader.join()
    return ProcessResult(exit, out.toString())
}

/**
 * Kills the process and its children (brew runs as bash -> ruby -> build tools; killing only the root leaves orphans).
 * SIGTERM first so brew can delete its build dir (several GB for llvm), then SIGKILL whatever is still alive after 30 s.
 */
private fun Process.killTree() {
    val tree = descendants().toList() + toHandle()
    tree.forEach { it.destroy() }
    val _ = runCatching { CompletableFuture.allOf(*tree.map { it.onExit() }.toTypedArray()).get(30, TimeUnit.SECONDS) }
    tree.filter { it.isAlive }.forEach { it.destroyForcibly() }
}

/**
 * Builds the tool-presence map by running all `which` checks in parallel.
 * Populate RunContext.toolsPresent before Phase 2 starts.
 */
fun buildToolsPresent(): Map<String, Boolean> =
    Tool.allBinaries
        .map { tool -> tool to CompletableFuture.supplyAsync { commandExists(tool) } }
        .associate { (tool, f) -> tool to f.get() }
