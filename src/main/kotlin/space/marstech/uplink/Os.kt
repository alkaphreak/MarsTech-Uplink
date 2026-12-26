package space.marstech.uplink

/**
 * Operating systems marstech-uplink runs on, with the default locations that differ between them.
 * Anything that is not macOS is handled as Linux.
 *
 * @param configPath default config file, relative to the home directory
 * @param logDir default log directory, in config.toml notation (`~` expanded on read)
 */
enum class Os(val label: String, val configPath: String, val logDir: String) {
    MACOS("macOS", "Library/Application Support/marstech/marstech-uplink/config.toml", "~/Library/Logs/marstech/marstech-uplink"),
    LINUX("Linux", ".config/marstech-uplink/config.toml", "~/.local/state/marstech-uplink");

    companion object {
        val current: Os by lazy { of(System.getProperty("os.name").orEmpty()) }

        internal fun of(osName: String): Os = if (osName.startsWith("Mac", ignoreCase = true)) MACOS else LINUX
    }
}
