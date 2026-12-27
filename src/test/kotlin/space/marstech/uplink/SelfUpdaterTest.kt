package space.marstech.uplink

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import space.marstech.uplink.updaters.publishedChecksum
import space.marstech.uplink.updaters.selfUpdate
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

private const val ASSET = "marstech-uplink-linux-x86_64.zip"

// SHA-256 of "abc", the FIPS 180-2 test vector
private const val ABC_SHA256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

/** Checksum control of the binary downloaded by selfUpdate() (MARSTECH-992). */
class SelfUpdaterTest {

    /** Runs a self-update to a far newer release whose zip holds [zipContent]. */
    private fun selfUpdateWith(checksums: ProcessResult, zipContent: String = "abc"): Pair<RunContext, List<List<String>>> {
        val calls = CopyOnWriteArrayList<List<String>>()
        val runner = ProcessRunner { cmd, _, _ ->
            calls += cmd
            when {
                cmd.last().endsWith("/releases/latest") -> ProcessResult(0, "{\"tag_name\": \"v99.0.0\"}\n")
                cmd.first() == "uname" -> ProcessResult(0, "x86_64\n")
                cmd.first() == "which" -> ProcessResult(0, "/opt/fake/marstech-uplink\n")
                cmd.last().endsWith("/checksums_sha256.txt") -> checksums
                "-o" in cmd && cmd.first() == "curl" -> {
                    File(cmd[cmd.indexOf("-o") + 1]).writeText(zipContent)
                    ProcessResult(0, "")
                }
                cmd.first() == "unzip" -> {
                    File(cmd[cmd.indexOf("-d") + 1], ASSET.removeSuffix(".zip")).writeText("binary")
                    ProcessResult(0, "")
                }
                else -> ProcessResult(0, "")
            }
        }
        val ctx = RunContext(processRunner = runner, os = Os.LINUX)
        ctx.selfUpdate()
        return ctx to calls
    }

    private fun assertNotInstalled(reason: String, checksums: ProcessResult, zipContent: String = "abc") {
        val (ctx, calls) = selfUpdateWith(checksums, zipContent)
        assertEquals(listOf("marstech-uplink self-update ($reason)"), ctx.summaryFailed.toList())
        assertTrue(ctx.summaryUpdated.isEmpty())
        assertTrue(calls.none { it.first() == "unzip" || it.first() == "mv" }, "nothing may be unpacked or installed")
    }

    @Test
    fun `a download matching the published checksum is installed`() {
        val (ctx, calls) = selfUpdateWith(ProcessResult(0, "$ABC_SHA256  $ASSET\n"))
        assertTrue(ctx.summaryFailed.isEmpty(), ctx.summaryFailed.toString())
        assertTrue(ctx.summaryUpdated.single().endsWith("99.0.0"))
        assertEquals("/opt/fake/marstech-uplink", calls.single { it.first() == "mv" }.last())
    }

    @Test
    fun `a truncated download is not installed`() =
        assertNotInstalled("checksum mismatch", ProcessResult(0, "$ABC_SHA256  $ASSET\n"), zipContent = "ab")

    @Test
    fun `a release without the asset checksum is not installed`() =
        assertNotInstalled("no checksum published for $ASSET", ProcessResult(0, "$ABC_SHA256  marstech-uplink.jar\n"))

    @Test
    fun `an unreachable checksum file blocks the install`() =
        assertNotInstalled("checksums_sha256.txt download failed, exit 22", ProcessResult(22, "curl: (22) 404\n"))

    @Test
    fun `publishedChecksum matches the exact asset name and ignores malformed hashes`() {
        val published = "1234  $ASSET\n${"a".repeat(64)}  old-$ASSET\n${ABC_SHA256.uppercase()} *$ASSET\n"
        assertEquals(ABC_SHA256, publishedChecksum(published, ASSET))
        assertNull(publishedChecksum("not a checksum file", ASSET))
    }
}
