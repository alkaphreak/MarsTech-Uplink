package space.marstech.uplink

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Holds configuration and mutable state for a single marstech-uplink run.
 * Passed by reference to all updater components.
 */
class RunContext(
    val dryRun: Boolean = false,
    val backupOnly: Boolean = false,
    val onlyTool: String? = null,
    /** Runs external commands; `null` = real processes. Tests inject a fake (see [ProcessRunner]). */
    val processRunner: ProcessRunner? = null,
    /** Monotonic clock in nanoseconds for timeout checks; tests inject a fake to simulate long runs. */
    val nanoClock: () -> Long = System::nanoTime,
    val os: Os = Os.current,
) {
    // Summary state — thread-safe collections for parallel producers
    val summaryUpdated  = CopyOnWriteArrayList<String>()
    val summarySkipped  = CopyOnWriteArrayList<String>()
    val summaryFailed   = CopyOnWriteArrayList<String>()
    val summaryWarnings = CopyOnWriteArrayList<String>()
    val restartRequired = AtomicBoolean(false)
    val startTimeMs: Long = System.currentTimeMillis()

    /**
     * Per-task elapsed time in milliseconds, keyed by the task label (e.g. "brew", "sdkman").
     * Populated by [launchAsync] after each task completes. Used in the SUMMARY to identify
     * slow tools at a glance.
     */
    val taskDurations = ConcurrentHashMap<String, Long>()

    /**
     * Pre-populated before Phase 2 starts.
     * All updater functions check toolPresent() which reads from this map first,
     * falling back to a live `which` call if the key is absent.
     */
    @Volatile var toolsPresent: Map<String, Boolean> = emptyMap()

    /**
     * Per-task output buffer — prevents interleaving on the terminal.
     * Set by initTaskBuffer(), flushed by flushTaskBuffer(), removed by clearTaskBuffer().
     */
    internal val taskBuffer = ThreadLocal<StringBuilder>()

    /**
     * Per-thread tool label used to tag log lines (e.g. "brew", "sdkman").
     * Set alongside taskBuffer so every buffered line carries its origin.
     */
    internal val threadLabel = ThreadLocal<String>()

    /**
     * Returns true when the tool should be executed this run.
     *
     * Rules (in priority order):
     * 0. A tool that does not exist on this system ([Tool.os]) never runs.
     * 1. If `--only <tool>` is specified and matches → always run (CLI overrides config).
     * 2. If `--only <tool>` is specified but does NOT match → skip.
     * 3. If no `--only` filter → run only if the tool is enabled in config.toml.
     */
    fun shouldRun(tool: String): Boolean {
        if (Tool.fromName(tool)?.let { os in it.os } == false) return false
        if (onlyTool != null) return onlyTool.equals(tool, ignoreCase = true)
        return Config.appConfig.tools.isEnabled(tool)
    }

    /**
     * True when this run updates [tool] through topgrade: its own updater must not run as well.
     * Without topgrade on the machine the updaters run themselves; so does the one named by `--only`.
     */
    fun runsViaTopgrade(tool: Tool): Boolean =
        tool.topgrade != null && onlyTool == null && shouldRun(tool.key) && shouldRun(Tool.TOPGRADE.key) && toolPresent("topgrade")

    /**
     * Returns cached tool-presence result; falls back to a live `which` check if the key is unknown
     * (through [processRunner] when one is injected).
     */
    fun toolPresent(cmd: String): Boolean =
        toolsPresent[cmd]
            ?: processRunner?.let { runCatching { it.run(listOf("which", cmd), null, null).exitCode == 0 }.getOrDefault(false) }
            ?: commandExists(cmd)

    /**
     * Drops the startup probe result for [cmd] and checks it live again, caching the new answer.
     * Needed after brew relinks a keg: [toolPresent] alone would keep returning the cached `false`.
     * Synchronized: the npm and cargo tasks both run right after brew and would otherwise overwrite
     * each other's copy of the map.
     */
    @Synchronized
    fun recheckTool(cmd: String): Boolean {
        toolsPresent = toolsPresent - cmd
        return toolPresent(cmd).also { toolsPresent = toolsPresent + (cmd to it) }
    }

    // -------------------------------------------------------------------------
    // Buffered output + real-time log
    // -------------------------------------------------------------------------

    /**
     * Writes [msg] to the log file immediately with a timestamp and the current
     * thread's tool label. Multi-line strings are split per line.
     */
    fun logImmediate(msg: String) {
        val label = threadLabel.get() ?: "main"
        Config.logLine(label, msg)
    }

    /**
     * Prints a message to the task buffer (async context) or directly to stdout
     * (main thread). In both cases the message is also written to the log file
     * immediately so entries appear in real-time regardless of buffer state.
     * Pass `log = false` for output that was already streamed to the log (`runCaptured(stream = true)`).
     */
    fun bufPrint(msg: String = "", log: Boolean = true) {
        if (log) logImmediate(msg)
        val buf = taskBuffer.get()
        when {
            buf != null -> buf.appendLine(msg)
            else        -> println(msg)
        }
    }

    /** Initializes the task buffer and label for the current thread. */
    fun initTaskBuffer(label: String) {
        threadLabel.set(label)
        taskBuffer.set(StringBuilder())
    }

    /**
     * Atomically flushes the task buffer to stdout (terminal only).
     * The log was already written line-by-line via [logImmediate]; no double-logging.
     */
    fun flushTaskBuffer() {
        val buf = taskBuffer.get() ?: return
        val text = buf.toString()
        if (text.isNotEmpty()) {
            synchronized(System.out) {
                print(text)
                System.out.flush()
            }
        }
        buf.clear()
    }

    /** Removes the task buffer and label for the current thread. */
    fun clearTaskBuffer() {
        taskBuffer.remove()
        threadLabel.remove()
    }
}