# MarsTech-Uplink

macOS and Linux system updater — Kotlin/Maven CLI tool compiled to a GraalVM native binary. Manages Homebrew, SDKMAN, npm, and more from a single command.

## Install

Download the native binary from the [latest release](https://github.com/alkaphreak/MarsTech-Uplink/releases/latest).
On Apple Silicon:

```zsh
curl -fsSLO https://github.com/alkaphreak/MarsTech-Uplink/releases/latest/download/marstech-uplink-osx-aarch_64.zip
unzip marstech-uplink-osx-aarch_64.zip
mkdir -p ~/.local/bin
mv marstech-uplink-osx-aarch_64 ~/.local/bin/marstech-uplink
chmod +x ~/.local/bin/marstech-uplink
```

If you download the zip with a browser instead, macOS may block the binary: run
`xattr -d com.apple.quarantine ~/.local/bin/marstech-uplink` once.

On Intel, replace `aarch_64` with `x86_64`. `~/.local/bin` must be in your `PATH`. Later versions
install with `marstech-uplink --only selfupdate`.

To build from source instead, run `./build-install.sh` on the target Mac (see
[Install native binary](#install-native-binary)). A build from `main` is a SNAPSHOT: `selfupdate` keeps
it until a release with the same or a higher version is out.

## Requirements

- macOS (Apple Silicon or Intel) or Linux x86_64 — see [Platform compatibility](#platform-compatibility)
- On Linux: [topgrade](https://github.com/topgrade-rs/topgrade) 18 and its config file — see [Linux](#linux)
- Java 25+ only needed to **build** or to run the fat JAR; the native binary has no runtime dependency
- GraalVM JDK with `native-image` for native compilation (SDKMAN: `sdk install java 25.0.1-graalce`)
- Maven 3.9+ for building

## Usage

```zsh
marstech-uplink                       # Run all updates
marstech-uplink --dry-run             # Preview actions without executing
marstech-uplink --only brew           # Run a single updater
marstech-uplink --only selfupdate     # Check for a newer marstech-uplink and install it
marstech-uplink --backup-only         # Backup shell configs and KeeWeb only
marstech-uplink --config ~/my.toml   # Use a custom config file
marstech-uplink --help
```

### Tools for `--only`

| Tool         | Description                                                                             |
|--------------|-----------------------------------------------------------------------------------------|
| `brew`       | Homebrew formulae and casks (macOS)                                                     |
| `topgrade`   | System packages and tools, through topgrade (Linux)                                     |
| `sdkman`     | SDKMAN! candidates                                                                      |
| `npm`        | npm and global packages                                                                 |
| `uv`         | UV Python package manager                                                               |
| `codex`      | Codex CLI (Homebrew-managed cask, macOS)                                                |
| `rustup`     | Rust toolchain                                                                          |
| `cargo`      | Cargo-installed binaries (requires `cargo-update` crate)                               |
| `pipx`       | pipx-managed tools                                                                      |
| `pip`        | pip / pip3 itself (`pip install --upgrade pip`)                                         |
| `gh`         | GitHub CLI extensions                                                                   |
| `macos`      | macOS software updates                                                                  |
| `mas`        | Mac App Store applications (macOS)                                                      |
| `ohmyzsh`    | Oh My Zsh framework                                                                     |
| `selfupdate` | Self-update — checks GitHub Releases and replaces the binary if a newer version exists, once its SHA-256 matches the published one |

## Linux

On Linux, [topgrade](https://github.com/topgrade-rs/topgrade) performs the updates; marstech-uplink runs it
without prompts and turns its output into the run report (`docs/adr/0001-topgrade-on-linux.md`):

- Steps are chosen in topgrade's own config (`config_file` in `[topgrade]`), which must exist. Set
  `assume_yes = true` and `display_time = true` there: the step durations come from that clock.
- `sdkman`, `npm`, `uv`, `rustup`, `cargo`, `pipx`, `pip`, `gh` and `ohmyzsh` are left to topgrade when it is
  installed; one set to `false` in `[tools]` is disabled there too (`ohmyzsh` with every shell plugin
  manager). Without it they run on their own and the summary warns that the system packages were not updated.
- apt and snap need sudo: an unattended run needs a `NOPASSWD` rule for the exact commands topgrade issues.
- A pending restart (`/var/run/reboot-required`) is reported, never performed.
- A tool left to topgrade that topgrade skips although it is installed is listed under `Skipped:` with the
  reason (e.g. `cargo` without `cargo-update`); a skipped system step is a failure. For npm under a version manager, its `bin` directory must come
  first in the scheduler's `PATH`.
- On a timeout during the system step, apt may still be running as root: check with `dpkg --audit`.

## Build

```zsh
# Compile and run tests
mvn verify

# Fat JAR
mvn package
java -jar target/marstech-uplink.jar --dry-run

# GraalVM native binary — requires GraalVM JDK with native-image
mvn -Pnative package
```

## Install native binary

```zsh
mvn -Pnative package && cp target/marstech-uplink ~/.local/bin/marstech-uplink && chmod +x ~/.local/bin/marstech-uplink
```

Preferred automated flow (SDKMAN bootstrap + build + install + smoke test):

```zsh
./build-install.sh
```

## Platform compatibility

| Platform          | Binary type       | Status       | Notes                                      |
|-------------------|-------------------|--------------|--------------------------------------------|
| macOS Intel x86_64 | Native (x86_64)  | Supported    | Built on `macos-15-intel` GitHub runner    |
| macOS Apple Silicon (M-series) | Native (aarch64) | Supported | Built on `macos-latest` (ARM64) GitHub runner |
| macOS Apple Silicon (M-series) | Intel binary via Rosetta 2 | Fallback | Runs transparently but slower than native |
| Linux x86_64      | Native (x86_64)   | Supported    | Built on `ubuntu-latest` GitHub runner     |

- The `build-install.sh` script always compiles a binary native to the machine it runs on.
- Each release attaches `marstech-uplink-osx-x86_64.zip`, `marstech-uplink-osx-aarch_64.zip`, `marstech-uplink-linux-x86_64.zip` (the names `selfUpdate()` downloads), `marstech-uplink.jar` and `checksums_sha256.txt` (without it `selfUpdate()` refuses to install).
- On Apple Silicon, always prefer a native `aarch64` build for best performance.
- The fat JAR (`target/marstech-uplink.jar`, from `mvn package`) runs on macOS and Linux with Java 25+.

## Project structure

```
src/main/kotlin/space/marstech/uplink/
├── Main.kt          # picocli @Command entry point, phase orchestration
├── Tool.kt          # Tool enum: single source for --only values, [tools] keys and probed binaries
├── Os.kt            # macOS/Linux detection and per-system default paths
├── Config.kt        # paths, env var resolution, log management
├── Colors.kt        # ANSI color constants (jansi-managed TTY detection)
├── RunContext.kt    # run state, buffered output, tool cache
├── ProcessUtils.kt  # runProcess, captureOutput, runCaptured, commandExists
├── Backups.kt       # backupShellConfigs, backupKeewebDb, pruneShellSnapshots, pruneKeewebBackups
├── updaters/        # one <Tool>Updater.kt per tool (Brew, Sdkman, Npm, Uv, Codex, Rustup, Cargo, Pipx, Pip, Gh, Macos, Mas, OhMyZsh, Topgrade, Self)
├── PreFlight.kt     # checkTouchIdSudo
└── Summary.kt       # printSummary, sendNotification, phase headers
```

## Tech stack

| Component | Choice                       |
|-----------|------------------------------|
| Language  | Kotlin 2.3+                  |
| Build     | Maven                        |
| CLI       | picocli 4.7.6                |
| ANSI      | jansi 2.4.1                  |
| Native    | GraalVM native-maven-plugin  |
| Release   | JReleaser 1.15.0             |
| Testing   | JUnit 5 + Mockito-Kotlin     |

## Configuration

On the first run, marstech-uplink creates a config file at:

```
~/Library/Application Support/marstech/marstech-uplink/config.toml   # macOS
~/.config/marstech-uplink/config.toml                                # Linux
```

Edit it to set your actual paths:

```toml
[paths]
# Folder where .profile and .zshrc snapshots are stored
shell_snapshot_dir = "~/MyWorkspace/My-Configs"
# KeePass database to back up
keeweb_source      = "~/KeeWeb/myKeeweb.kdbx"
# Destination folder for KeeWeb backups
keeweb_backup_dir  = "~/Backup/Apps/KeeWeb"
# Directory where daily log files are written
log_dir            = "~/Library/Logs/marstech/marstech-uplink"

[backups]
# Number of shell-config snapshots to keep per device
shell_snapshot_retention = 3
# Number of KeeWeb database backups to keep per device
keeweb_retention         = 5
# Number of daily log files to keep
log_retention            = 5

[tools]
# Set to false to permanently skip a tool on every run
brew          = true
codex         = true
sdkman        = true
npm           = true
uv            = true
rustup        = true
cargo         = true
pipx          = true
pip           = true
gh            = true
macos         = true
mas           = true
ohmyzsh       = true
selfupdate    = true
backup_shells = true
backup_keeweb = true

[brew]
# Kill the brew upgrade (formulae, then casks) past this many minutes in total
upgrade_timeout_minutes = 30
# Fail fast on formulae without a bottle instead of building from source
skip_build_from_source  = false
# Casks left out of the unattended upgrade, e.g. ones that prompt for an admin
# password (pkg installers, system launchd services). One line: ["a", "b"]
exclude_casks           = []
```

On Linux, `[tools]` lists `topgrade` instead of `brew`, `codex`, `macos` and `mas`, and `[topgrade]` replaces
`[brew]`:

```toml
[topgrade]
# topgrade's own config, where its steps are chosen
config_file     = "~/.config/topgrade.toml"
# Kill topgrade past this many minutes
timeout_minutes = 240
```

Missing keys are added to the file automatically on the next run. An unknown section or key, a
duplicate, or an invalid value (wrong type, retention or timeout below 1, multi-line array) is ignored
in favor of the default and reported with its line number at startup and in the final summary warnings.

Excluded casks that are outdated are listed under `Skipped:` in the summary; upgrade them by
hand with `brew upgrade --cask <name>`.


Changes take effect immediately on the next run — no restart needed.

## Summary warnings

The final summary lists every warning of the run on its `Warnings:` line. Besides each tool's
own failures, two warnings point at a run that needs attention before it breaks:

- **Near timeout**: a command that finishes at 90% of its timeout or later (the brew budget,
  formulae and casks together, or the built-in limits of omz, mas, softwareupdate and the KeeWeb
  copy; timeouts under a minute are not checked), e.g.
  `'brew upgrade (formulae + casks)' took 235m 48s of its 240m 0s timeout (98%)`. One more slow
  run and it is killed: raise the limit or look at what slowed it down.
- **pipx**: `pipx upgrade-all failed: <packages> (<first error line>)`, or the invalid interpreter
  line or traceback exception pipx printed; a bare `pipx upgrade-all failed` means the output
  matched none of them, read the log.

## Log file

Default location (configurable via `log_dir` in `config.toml`):

- macOS: `~/Library/Logs/marstech/marstech-uplink/marstech-uplink-YYYY-MM-DD.log`
- Linux: `~/.local/state/marstech-uplink/marstech-uplink-YYYY-MM-DD.log`

## Related

- Source `.kts` (being retired): `Marstech-Configs/scripts/Mac/marstech-uplink.main.kts`
- YouTrack: MARSTECH-635
