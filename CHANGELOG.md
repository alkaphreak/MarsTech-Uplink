# Changelog

All notable changes to this project will be documented in this file.

Format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).
Versions follow [Semantic Versioning](https://semver.org/).

---

## [Unreleased]

### Security

- Self-update installs a downloaded binary only when its SHA-256 matches the release's
  `checksums_sha256.txt`; a mismatch, a missing entry or an unreachable checksum file keeps the installed
  version and fails the run. Versions up to 1.2.0 lack this check, so they install the first release that
  has it unchecked (MARSTECH-992)

---

## [1.2.0] — 2026-12-26

### Added

- Linux support (MARSTECH-992): on Linux, topgrade performs the updates (apt, snap, flatpak, SDKMAN, npm,
  pipx, containers, ...) and marstech-uplink runs it unattended, then reports each step in its summary with
  its duration, the apt and snap counts, available firmware updates and a pending restart. New `topgrade`
  tool and `[topgrade]` config section (`config_file`, `timeout_minutes`); config in
  `~/.config/marstech-uplink/`, logs in `~/.local/state/marstech-uplink/`, notification through
  `notify-send`. The tools topgrade covers are left to it, and run on their own when it is not installed
- Releases attach a native Linux binary, `marstech-uplink-linux-x86_64.zip`
- Summary warning when a command with a timeout of a minute or more finishes at 90% of it or
  later, e.g. `'brew upgrade (formulae + casks)' took 235m 48s of its 240m 0s timeout (98%)`: one
  more slow run and it is killed (MARSTECH-989). brew is checked once on its shared budget; omz,
  mas, softwareupdate and the KeeWeb copy on their own limits
- The `pipx upgrade-all failed` warning names the failed packages and the first error line pipx
  printed, else the invalid interpreter line or the traceback exception (MARSTECH-989)

### Changed

- Toolchain: Kotlin 2.3.21 -> 2.5.0, JDK 21 -> 25 (pom, CI and release workflows aligned on
  the GraalVM CE 25 already pinned in `.sdkmanrc`), Maven 3.10.2 pinned in `.sdkmanrc`;
  building from source or running the fat JAR now needs Java 25+ (MARSTECH-974). The native
  jobs pin GraalVM CE 25.0.1, the last build for macOS x64, and CI now builds and smoke-tests
  the native image on Intel and Apple Silicon
- Best-effort cleanups (`runCatching` on temp files, log writes, process teardown) mark their
  ignored result explicitly, as the Kotlin 2.5 unused return value checker requires (MARSTECH-974)
- A tool that does not exist on the running system (`brew` on Linux, `topgrade` on macOS) is refused by
  `--only` and left out of the generated config (MARSTECH-992)

### Fixed

- A topgrade run stopped before its summary lists the steps already done, and an up-to-date snap step is
  recognised on a system set to another language (MARSTECH-992)
- Self-update on Linux would have downloaded the macOS Intel binary and installed it over the running one:
  it now picks the binary of the running system, and skips on an architecture without a published binary (MARSTECH-992)
- A missing KeeWeb source was reported as a failed backup when `cp` prints translated messages (MARSTECH-992)

---

## [1.1.5] — 2026-11-23

### Fixed

- A failed `sdk selfupdate`, `sdk update` or `sdk upgrade` also keeps SDKMAN out of `Updated:`,
  not only a `Stop!` line: the warning and the Updated entry used to show together (MARSTECH-944)

---

## [1.1.4] — 2026-11-23

### Fixed

- A failed SDKMAN install (`Stop! java X is not available`) now raises a run warning, and SDKMAN
  is no longer listed under `Updated:`: the `sdk upgrade` output was never read, so the failure
  went unreported (MARSTECH-944)

---

## [1.1.3] — 2026-11-18

### Fixed

- A local `-SNAPSHOT` build that outranks the latest release is still kept, but now raises a run
  warning instead of "already at the latest version": its version says nothing about the fixes it
  carries (the Air stayed on 1.2.0-SNAPSHOT without the MARSTECH-903 fix)
- Self-update installs release X.Y.Z over a local X.Y.Z-SNAPSHOT build: the qualifier used to be
  dropped, so both compared equal and the release was never installed

---

## [1.1.2] — 2026-11-16

### Fixed

- The NPM phase always runs after brew, so a node upgrade no longer relinks the keg over the npm that
  `npm install -g npm@latest` just installed. A run now takes about as long as the npm phase more,
  since npm no longer overlaps brew (MARSTECH-903)

---

## [1.1.1] — 2026-11-12

### Fixed

- Cask upgrade runs under `HOMEBREW_NO_SUDO=1`: a cask step needing sudo fails at once instead of
  waiting on a password prompt in a terminal run (5h43 hang on proton-mail); a failure mentioning sudo
  gets an `exclude_casks` hint in the summary (MARSTECH-884)
- Failure warnings keep the cause lines brew prints after "Here's the output:" (MARSTECH-874)
- Release publishes the zipped binaries `selfUpdate` expects (MARSTECH-834)

### Changed

- `.gitignore` ignores Claude Code local files (MARSTECH-878)

---

## [1.1.0] — 2026-11-03

### Added

- `Tool` enum (`Tool.kt`) — single source of truth for the `--only` values, the `[tools]` config keys
  and the binaries probed in PATH; replaces six hand-maintained copies of the tool list
- `--only pip` — was listed in `--help` but rejected by the CLI
- `selfUpdate()` updater — checks GitHub Releases for a newer version, downloads the correct
  platform binary (`aarch_64` or `x86_64`), and replaces the installed binary atomically via `mv`
- `selfupdate` config key in `[tools]` section — disable with `selfupdate = false` in `config.toml`
- `compareVersions()` — semver comparison helper (internal, unit-tested)
- Task timing breakdown in SUMMARY terminal (`Timings:` table, sorted slowest-first) and in log
- `Config.UPLINK_VERSION` — read from `version.properties`, stamped from the pom `<version>` at build time
- `parseBrewCannotUpgradeCasks()` — detects `Warning: The cask '...' cannot be upgraded as-is`
  lines in `brew upgrade` output; routes to `summaryWarnings` with a `brew reinstall --cask` hint
- `extractDeprecatedFromDoctorOutput()` — parses `brew doctor` deprecated formula/cask names
- `brew doctor` now always runs (not only on upgrade failure); deprecated packages surface in SUMMARY

- `ProcessRunner` seam (`RunContext.processRunner`, `null` = real processes) — updater tests inject a
  `FakeProcessRunner`, so they no longer run `softwareupdate`/`which` and now cover the real (non dry-run)
  failure, timeout and restart branches

- Config validation — unknown sections/keys, duplicates and invalid values (wrong type, retention or
  timeout below 1, multi-line array) now fall back to the default with a line-numbered warning in the
  start banner and the summary, instead of being silently ignored

### Changed

- Split the 950-line `Updaters.kt` into one file per tool under the `updaters` package
  (`updaters/<Tool>Updater.kt`); no behavior change

### Fixed

- A ` #` inside a quoted config value (e.g. `"~/My #1 dir"`) no longer truncates the value
- Released binaries reported a hardcoded `1.0.0` (in `--version` and self-update) whatever the
  released version, so self-update kept reinstalling the latest release on every run
- Race condition between `brew outdated` and `brew update`: `CompletableFuture.supplyAsync`
  removed — both commands now run sequentially, eliminating `lockf: already locked` errors
- `codexUpdate()` now uses `--cask` flag (`brew outdated --cask codex` / `brew upgrade --cask codex`),
  fixing `Error: No such keg: /usr/local/Cellar/codex`
- `brewLinkUnlinkedKegs()` now uses `runCaptured` instead of `runProcess` — detects
  `is not writable` errors and surfaces an actionable `sudo chown` fix in `summaryWarnings`

---

## [1.0.0] — 2026-05-14 (never tagged: its release run failed on the retired `macos-13` runner)

### Added

- Initial release — replaces the legacy `marstech-uplink.main.kts` Kotlin script
- GraalVM native binary compilation via `native-maven-plugin` (no JVM at runtime)
- `build-install.sh` — automated SDKMAN bootstrap, native build, install, and smoke test
- Phase model: pre-flight, backups, parallel updates via `launchAsync`, summary
- Parallel updaters: `brew`, `codex`, `sdkman`, `npm`, `uv`, `rustup`, `cargo`, `pipx`, `gh`, `macos`, `mas`, `ohmyzsh`
- `cargo` updater via `cargo install-update -a` (requires `cargo-update` crate)
- Backups: shell config snapshots (`.profile` / `.zshrc`) and KeeWeb database
- Retention: per-device rotation for shell snapshots and KeeWeb backups
- Device-scoped backup filenames (`YYYY-MM-DD-<device>-<source>`)
- `~/.local/bin` install target + `~/.local/bin` PATH hint
- TOML config auto-created with defaults on first run; missing keys auto-injected on subsequent runs
- Configurable paths, retention counts, and per-tool enable/disable flags
- Structured real-time logs with daily rotation (`~/Library/Logs/marstech/marstech-uplink/`)
- `--dry-run`, `--only <tool>`, `--backup-only`, `--config <path>` CLI flags
- ANSI color output via Jansi with automatic TTY detection
- JUnit 5 unit tests: retention (KeeWeb + shell snapshots), updater smoke tests, ProcessUtils
- JReleaser 1.15.0 release pipeline — pre-built binaries for both Intel and Apple Silicon

### Fixed

- Double path `repoRoot/confs/snapshots/confs/snapshots` in shell snapshot destination
- GraalVM/Jansi native-access warning (`--enable-native-access=ALL-UNNAMED`)
- `DynamicProxyConfigurationResources` deprecation warning (empty `proxy-config.json` removed)
- Maven kapt `Duplicate source root` warning (redundant `<sourceDirs>` removed from `pom.xml`)
- SDKMAN bootstrap in `build-install.sh` — `auto_env` cd-hook race fixed

[Unreleased]: https://github.com/Alkaphreak/marstech-uplink/compare/v1.1.0...HEAD
[1.1.0]: https://github.com/Alkaphreak/marstech-uplink/releases/tag/v1.1.0
