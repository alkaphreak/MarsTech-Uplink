package space.marstech.uplink.updaters

import space.marstech.uplink.Colors.GREEN
import space.marstech.uplink.Colors.RED
import space.marstech.uplink.Colors.RESET
import space.marstech.uplink.Colors.YELLOW
import space.marstech.uplink.Config
import space.marstech.uplink.Os
import space.marstech.uplink.RunContext
import space.marstech.uplink.captureOutput
import space.marstech.uplink.runCaptured
import space.marstech.uplink.section
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory

private const val GITHUB_OWNER = "Alkaphreak"
private const val GITHUB_REPO  = "marstech-uplink"
private const val CHECKSUMS_ASSET = "checksums_sha256.txt"

fun RunContext.selfUpdate() {
    section("Self-update check")

    if (dryRun) {
        bufPrint("[DRY-RUN] Current version : ${Config.UPLINK_VERSION}")
        bufPrint("[DRY-RUN] Would check GitHub ($GITHUB_OWNER/$GITHUB_REPO) for a newer version")
        summaryUpdated += "marstech-uplink (self-update — dry-run)"
        return
    }

    // An unstamped build has no comparable version: any release would look newer and be reinstalled.
    if (Config.UPLINK_VERSION == Config.DEV_VERSION) {
        bufPrint("${YELLOW}Unversioned build (not packaged by Maven) — skipping self-update$RESET")
        summarySkipped += "marstech-uplink self-update (unversioned dev build)"
        return
    }

    val latestTag = fetchLatestReleaseTag()
    if (latestTag == null) {
        bufPrint("${YELLOW}Could not reach GitHub to check for updates$RESET")
        summaryWarnings += "marstech-uplink: could not check for updates (no published release, no network or rate limited)"
        return
    }

    val latestVersion = latestTag.trimStart('v')
    bufPrint("Current version : ${Config.UPLINK_VERSION}")
    bufPrint("Latest release  : $latestVersion ($latestTag)")

    if (compareVersions(latestVersion, Config.UPLINK_VERSION) <= 0) {
        snapshotWarning(Config.UPLINK_VERSION, latestVersion)?.let {
            bufPrint("$YELLOW$it$RESET")
            summaryWarnings += it
            return
        }
        bufPrint("marstech-uplink is already at the latest version")
        summarySkipped += "marstech-uplink self-update (already at ${Config.UPLINK_VERSION})"
        return
    }

    val arch = captureOutput("uname", "-m")?.trim() ?: "x86_64"
    val binaryName = releaseBinaryName(os, arch)
    if (binaryName == null) {
        bufPrint("${YELLOW}No release binary for ${os.label} $arch — skipping self-update$RESET")
        summarySkipped += "marstech-uplink self-update (no release binary for ${os.label} $arch)"
        return
    }
    val assetName   = "$binaryName.zip"
    val downloadUrl = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/download/$latestTag/$assetName"

    val installPath = detectInstallPath()
    if (installPath == null) {
        bufPrint("${YELLOW}marstech-uplink not found in PATH or ~/.local/bin — skipping self-update$RESET")
        summarySkipped += "marstech-uplink self-update (install path not found)"
        return
    }

    bufPrint("Updating ${Config.UPLINK_VERSION} → $latestVersion  [$arch / $assetName]")
    bufPrint("Install target  : $installPath")

    // A fresh private directory: nothing but the checked zip can end up in what gets installed.
    val tmpDir = createTempDirectory("marstech-uplink-update-").toFile()
    val tmpZip = File(tmpDir, assetName)
    try {
        bufPrint("Downloading $assetName...")
        val dlResult = runCaptured(
            "curl", "-fsSL", "--max-time", "60", "-o", tmpZip.absolutePath, downloadUrl,
            timeoutSeconds = 70
        )
        if (dlResult.exitCode != 0) {
            bufPrint("${RED}Download failed (exit ${dlResult.exitCode})$RESET")
            if (dlResult.output.isNotBlank()) bufPrint(dlResult.output)
            summaryFailed += "marstech-uplink self-update (download failed)"
            return
        }

        val checksumProblem = releaseChecksumProblem(latestTag, assetName, tmpZip)
        if (checksumProblem != null) {
            bufPrint("${RED}$checksumProblem: keeping ${Config.UPLINK_VERSION}$RESET")
            summaryFailed += "marstech-uplink self-update ($checksumProblem)"
            return
        }
        bufPrint("SHA-256 checked against $CHECKSUMS_ASSET")

        val unzipResult = runCaptured("unzip", "-o", "-d", tmpDir.absolutePath, tmpZip.absolutePath)
        if (unzipResult.exitCode != 0) {
            bufPrint("${RED}Unzip failed$RESET")
            if (unzipResult.output.isNotBlank()) bufPrint(unzipResult.output)
            summaryFailed += "marstech-uplink self-update (unzip failed)"
            return
        }

        val newBinary  = tmpDir.walkTopDown().firstOrNull { it.name == binaryName && it.isFile }
        if (newBinary == null) {
            bufPrint("${RED}Binary '$binaryName' not found in downloaded archive$RESET")
            summaryFailed += "marstech-uplink self-update (binary not found in archive)"
            return
        }

        newBinary.setExecutable(true)
        val mvResult = runCaptured("mv", newBinary.absolutePath, installPath)
        if (mvResult.exitCode != 0) {
            bufPrint("${RED}Failed to install new binary at $installPath$RESET")
            bufPrint("Hint: check write permissions — try: sudo chown \$(whoami) $installPath")
            summaryFailed += "marstech-uplink self-update (install failed — permission denied?)"
            return
        }

        bufPrint("${GREEN}Updated: ${Config.UPLINK_VERSION} → $latestVersion$RESET")
        bufPrint("Restart your terminal for the new version to take effect.")
        summaryUpdated += "marstech-uplink ${Config.UPLINK_VERSION} → $latestVersion"
    } finally {
        val _ = runCatching { tmpDir.deleteRecursively() }
    }
}

/**
 * Why [zip] must not be installed, null when its SHA-256 is the one the release publishes for [assetName].
 * This catches a truncated or corrupted download, not a compromised release: both files come from it.
 */
internal fun RunContext.releaseChecksumProblem(tag: String, assetName: String, zip: File): String? {
    val result = runCaptured(
        "curl", "-fsSL", "--max-time", "30",
        "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/download/$tag/$CHECKSUMS_ASSET",
        timeoutSeconds = 40
    )
    if (result.exitCode != 0) {
        if (result.output.isNotBlank()) bufPrint(result.output)
        return "$CHECKSUMS_ASSET download failed, exit ${result.exitCode}"
    }
    val expected = publishedChecksum(result.output, assetName) ?: return "no checksum published for $assetName"
    val actual = runCatching { sha256(zip) }.getOrElse { return "downloaded file unreadable" }
    return if (actual == expected) null else "checksum mismatch"
}

/** SHA-256 of [assetName] in `sha256sum` output ([checksums]), lowercase, null when it is not listed. */
internal fun publishedChecksum(checksums: String, assetName: String): String? =
    checksums.lineSequence()
        .map { it.trim().split(Regex("""\s+\*?"""), limit = 2) }
        .firstOrNull { it.size == 2 && it[1] == assetName && Regex("[0-9a-fA-F]{64}").matches(it[0]) }
        ?.first()?.lowercase()

internal fun sha256(file: File): String =
    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toHexString()

/** Name of the native binary published for this system (its zip adds `.zip`), null when the release has none. */
internal fun releaseBinaryName(os: Os, arch: String): String? = when (os) {
    Os.MACOS -> "marstech-uplink-osx-" + if (arch == "arm64") "aarch_64" else "x86_64"
    Os.LINUX -> "marstech-uplink-linux-x86_64".takeIf { arch == "x86_64" }
}

private fun RunContext.detectInstallPath(): String? {
    val fromWhich = captureOutput("which", "marstech-uplink")?.trim()
    if (!fromWhich.isNullOrBlank()) return fromWhich
    val fallback = "${Config.HOME}/.local/bin/marstech-uplink"
    return if (File(fallback).exists()) fallback else null
}

private fun RunContext.fetchLatestReleaseTag(): String? {
    // Prefer gh CLI if available — may be authenticated for higher rate limits
    if (toolPresent("gh")) {
        val tag = captureOutput(
            "gh", "release", "view",
            "--repo", "$GITHUB_OWNER/$GITHUB_REPO",
            "--json", "tagName",
            "--jq", ".tagName",
            timeoutSeconds = 10
        )?.trim()
        // captureOutput merges stderr: on a repo without releases gh prints "release not found".
        if (tag != null && Regex("""v?\d+(\.\d+)*""").matches(tag)) return tag
    }
    // Fallback: GitHub REST API via curl (public repo, no auth required)
    val json = captureOutput(
        "curl", "-fsSL", "--max-time", "10",
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest",
        timeoutSeconds = 15
    )
    if (!json.isNullOrBlank()) {
        return Regex(""""tag_name"\s*:\s*"([^"]+)"""").find(json)?.groupValues?.get(1)
    }
    return null
}

/**
 * A local SNAPSHOT build that outranks the latest release is kept (it may be a deliberate test
 * build), but its version says nothing about which fixes it carries: 1.2.0-SNAPSHOT built before
 * a fix outranks the 1.1.2 release that ships it. Surface it in the run recap instead of
 * reporting "up to date".
 */
internal fun snapshotWarning(current: String, latest: String): String? =
    if (current.endsWith("-SNAPSHOT"))
        "marstech-uplink: local build $current is kept, the latest release $latest is not installed " +
            "over it; reinstall release $latest unless this test build is deliberate"
    else null

/**
 * Compares two dotted version strings (e.g. "1.2.3" vs "1.3.0").
 * Returns positive when [a] > [b], negative when [a] < [b], 0 when equal.
 */
internal fun compareVersions(a: String, b: String): Int {
    val aParts = a.substringBefore('-').split(".").mapNotNull { it.toIntOrNull() }
    val bParts = b.substringBefore('-').split(".").mapNotNull { it.toIntOrNull() }
    val maxLen = maxOf(aParts.size, bParts.size)
    for (i in 0 until maxLen) {
        val diff = aParts.getOrElse(i) { 0 } - bParts.getOrElse(i) { 0 }
        if (diff != 0) return diff
    }
    // Same number: the release outranks its pre-release (1.2.0 > 1.2.0-SNAPSHOT), as in Maven.
    return (if ('-' in b) 1 else 0) - (if ('-' in a) 1 else 0)
}
