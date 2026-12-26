---
status: accepted
date: 2026-12-26
ticket: https://marstech.myjetbrains.com/youtrack/issue/MARSTECH-992
---

# On Linux, topgrade performs the updates and marstech-uplink drives it

## Context and Problem Statement

marstech-uplink only knew macOS. The Ubuntu PC needs the same unattended nightly update and the same
run report (summary, durations, warnings, log) as the Macs. Who performs the updates there?

## Considered Options

- topgrade run by marstech-uplink
- apt, snap and flatpak updaters written in marstech-uplink
- topgrade alone, scheduled directly

## Decision Outcome

Chosen option: "topgrade run by marstech-uplink", because topgrade already covers every package manager of
the PC and is maintained by its community, while marstech-uplink provides the report and the log format
the nightly audits read.

### Consequences

- Good: a new package manager on Linux needs no code here, only a topgrade step.
- Good: tools covered by both are left to topgrade, so nothing is updated twice.
- Bad: the report is parsed from topgrade's text output and may break on a major version (`TopgradeTest`).
- Bad: only apt and snap report what changed; the other steps report success or failure.
- Bad: steps without an entry in `[tools]` are chosen in topgrade's own config, a second file.

## Pros and Cons of the Options

### apt, snap and flatpak updaters written in marstech-uplink

- Good: precise report for each package manager.
- Bad: code to write and maintain for what topgrade already does, with a narrower coverage.

### topgrade alone, scheduled directly

- Good: no code.
- Bad: no shared report, no timeout, no restart notice, and a second log format to audit.
