package space.marstech.uplink

/** A topgrade step: [id] for its `--disable` option, [label] in its summary. */
data class TopgradeRef(val id: String, val label: String)

/**
 * Single source of truth for every task marstech-uplink knows about: the `--only` values,
 * the `[tools]` keys of config.toml and the binaries probed by [buildToolsPresent].
 * Declaration order is the order of the generated `[tools]` section.
 *
 * @param key name used both on the CLI (`--only <key>`) and in config.toml (`<key> = true`)
 * @param binaries commands whose presence is checked in PATH before the update phase
 * @param selectable false for backup tasks, which can only be toggled in config.toml
 * @param aliases alternative spellings accepted by [fromName]
 * @param os systems the tool exists on; elsewhere it is neither run, listed nor written to config.toml
 * @param topgrade the topgrade step that updates the tool, whose own updater is then not started
 * @param homeDir directory that proves the tool is installed when it has no binary in PATH, relative to the home directory
 */
enum class Tool(
    val key: String,
    val binaries: List<String> = emptyList(),
    val selectable: Boolean = true,
    val aliases: List<String> = emptyList(),
    val os: Set<Os> = Os.entries.toSet(),
    val topgrade: TopgradeRef? = null,
    val homeDir: String? = null,
) {
    BREW("brew", listOf("brew"), os = setOf(Os.MACOS)),
    CODEX("codex", listOf("codex"), os = setOf(Os.MACOS)),
    TOPGRADE("topgrade", listOf("topgrade"), os = setOf(Os.LINUX)),
    SDKMAN("sdkman", topgrade = TopgradeRef("sdkman", "SDKMAN!"), homeDir = ".sdkman"),
    NPM("npm", listOf("npm", "node"), topgrade = TopgradeRef("node", "npm")),
    UV("uv", listOf("uv"), topgrade = TopgradeRef("uv", "uv")),
    RUSTUP("rustup", listOf("rustup"), topgrade = TopgradeRef("rustup", "rustup")),
    CARGO("cargo", listOf("cargo"), topgrade = TopgradeRef("cargo", "cargo")),
    PIPX("pipx", listOf("pipx"), topgrade = TopgradeRef("pipx", "pipx")),
    PIP("pip", listOf("pip", "pip3"), topgrade = TopgradeRef("pip3", "pip3")),
    GH("gh", listOf("gh"), topgrade = TopgradeRef("github_cli_extensions", "GitHub CLI Extensions")),
    MACOS("macos", listOf("softwareupdate"), os = setOf(Os.MACOS)),
    MAS("mas", listOf("mas"), os = setOf(Os.MACOS)),
    OHMYZSH("ohmyzsh", listOf("omz"), topgrade = TopgradeRef("shell", "Oh My Zsh"), homeDir = ".oh-my-zsh"),
    SELFUPDATE("selfupdate", aliases = listOf("self-update", "self_update")),
    BACKUP_SHELLS("backup_shells", selectable = false, aliases = listOf("backup-shells")),
    BACKUP_KEEWEB("backup_keeweb", selectable = false, aliases = listOf("backup-keeweb"));

    companion object {
        /** Tools that exist on [os]. */
        fun supportedOn(os: Os): List<Tool> = entries.filter { os in it.os }

        /** Tools accepted by `--only` on this system. */
        val selectable: List<Tool> by lazy { supportedOn(Os.current).filter { it.selectable } }

        /** Every binary probed in PATH by [buildToolsPresent]. */
        val allBinaries: Set<String> get() = supportedOn(Os.current).flatMapTo(linkedSetOf()) { it.binaries }

        /** Resolves a CLI/config name (case-insensitive, aliases included); null when unknown. */
        fun fromName(name: String): Tool? = name.lowercase().let { n ->
            entries.firstOrNull { it.key == n || n in it.aliases }
        }
    }
}

/** Feeds picocli's `${COMPLETION-CANDIDATES}` for `--only`. */
class SelectableToolNames : Iterable<String> {
    override fun iterator(): Iterator<String> = Tool.selectable.map { it.key }.iterator()
}
