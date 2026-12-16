package com.github.kimqjaj.phonemcp.core.linux

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinuxCoreTest {
    private val paths = ProotCommand.Paths("/n/libproot.so", "/n/libproot-loader.so", "/f/rootfs", "/f/tmp")

    @Test fun argsStartWithProotAndEndWithTheCommand() {
        val a = ProotCommand.args(paths, listOf("/bin/bash", "-c", "echo hi"))
        assertEquals("/n/libproot.so", a.first())
        assertEquals(listOf("/bin/bash", "-c", "echo hi"), a.takeLast(3))
        val r = a.indexOf("-r")
        assertEquals("/f/rootfs", a[r + 1])
        assertTrue("--link2symlink" in a && "-0" in a && "--kill-on-exit" in a)
    }

    @Test fun guestEnvironmentIsClearedAndSetExplicitly() {
        val a = ProotCommand.args(paths, extraEnv = mapOf("FOO" to "bar"))
        val i = a.indexOf("-i")
        assertEquals("/usr/bin/env", a[i - 1])
        assertTrue("HOME=/root" in a && "FOO=bar" in a)
        assertTrue(a.indexOf("FOO=bar") < a.indexOf("/bin/bash"))
    }

    @Test fun extraBindsComeBeforeTheCommand() {
        val a = ProotCommand.args(paths, extraBinds = mapOf("/f/sys/stat" to "/proc/stat"))
        val i = a.indexOf("/f/sys/stat:/proc/stat")
        assertEquals("-b", a[i - 1])
        assertTrue(i < a.indexOf("/usr/bin/env"))
    }

    @Test fun fakeProcStatHasOneRowPerCpuAndAConsistentUptime() {
        val f = FakeProc.files(cpus = 8, nowEpochS = 1_000_000)
        val stat = f.getValue("/proc/stat").lines()
        assertTrue(stat[0].startsWith("cpu  "))
        assertEquals(8, stat.count { Regex("^cpu\\d+ ").containsMatchIn(it) })
        assertTrue("btime ${1_000_000 - 124}" in stat)
        assertEquals("124.00 800.00\n", f["/proc/uptime"])
        assertTrue(f.keys.all { it.startsWith("/proc/") })
    }

    @Test fun hostEnvPointsProotAtItsLoaderAndTmp() {
        assertEquals(
            mapOf("PROOT_TMP_DIR" to "/f/tmp", "PROOT_LOADER" to "/n/libproot-loader.so", "LD_LIBRARY_PATH" to "/n"),
            ProotCommand.hostEnv(paths),
        )
    }

    @Test fun safeRelativeNormalizesAndRejectsEscapes() {
        assertEquals("usr/bin/ls", RootfsEntries.safeRelative("./usr/bin/ls"))
        assertEquals("etc/passwd", RootfsEntries.safeRelative("/etc/passwd"))
        assertEquals("usr/lib", RootfsEntries.safeRelative("usr/bin/../lib/"))
        assertNull(RootfsEntries.safeRelative("../../data/x"))
        assertNull(RootfsEntries.safeRelative("usr/../../x"))
        assertNull(RootfsEntries.safeRelative("./"))
    }

    @Test fun hardLinksBecomeAbsoluteGuestSymlinks() {
        assertEquals("/usr/bin/coreutils", RootfsEntries.hardlinkAsSymlink("usr/bin/coreutils"))
        assertNull(RootfsEntries.hardlinkAsSymlink("../outside"))
    }

    @Test fun doneMarkerIsFoundOnlyInTheOutputNotInTheEchoedCommand() {
        val cmd = SetupSteps.withDoneMarker("apt-get update", "base")
        assertNull(SetupSteps.exitCode("$ $cmd\nReading package lists...", "base"))
        assertEquals(0, SetupSteps.exitCode("$ $cmd\nok\n__PMCP_DONE_base:0\n$ ", "base"))
        assertEquals(100, SetupSteps.exitCode("__PMCP_DONE_base:0\n__PMCP_DONE_base:100\n", "base"))
        assertNull(SetupSteps.exitCode("__PMCP_DONE_base:0", "claude"))
    }

    @Test fun npmInstallsAreRetried() {
        val c = SetupSteps.npmRetry("npm install x")
        assertTrue(c.startsWith("(for i in 1 2 3; do npm install x && exit 0;") && c.endsWith("done; exit 1)"))
        assertTrue(SetupSteps.Ai.GPT.installCommand.startsWith("(for i in 1 2 3"))
    }

    @Test fun mcpScriptRegistersEveryCliWithoutEmbeddingTheToken() {
        val s = McpRegistration.script(McpRegistration.localUrl(8765))
        assertTrue(s.contains("URL=\"http://127.0.0.1:8765/mcp\""))
        assertTrue(s.contains("cat /root/.phonemcp/token"))
        assertTrue(s.contains("/opt/claude-pinned/node_modules/.bin/claude mcp add"))
        assertTrue(s.contains("agy mcp add") && s.contains("codex mcp add"))
        assertTrue(s.contains("\"Authorization: Bearer \$T\""))
        assertFalse(s.contains("echo \"\$T\""))
    }

    @Test fun lastUrlFindsTheNewestLinkInRecentOutput() {
        val t = "old https://a.example/x\nBrowser didn't open? Use the URL below\n\nhttps://claude.ai/oauth/authorize?code=1&x=y\n\nPaste code here"
        assertEquals("https://claude.ai/oauth/authorize?code=1&x=y", UrlOpener.lastUrl(t))
        assertEquals("https://example.com/device", UrlOpener.lastUrl("Open https://example.com/device."))
        assertNull(UrlOpener.lastUrl("no links here"))
        assertNull(UrlOpener.lastUrl("https://old.example\n" + "line\n".repeat(50)))
    }

    @Test fun onlyWebLinksAreOpenable() {
        assertTrue(UrlOpener.isOpenable("https://claude.ai/oauth?a=b"))
        assertFalse(UrlOpener.isOpenable("intent://x#Intent;end"))
        assertFalse(UrlOpener.isOpenable("file:///etc/passwd"))
        assertFalse(UrlOpener.isOpenable("https://"))
    }

    @Test fun xdgOpenShimWritesTheRequestFileAtomically() {
        assertTrue(UrlOpener.SHIM.contains("> /root/.phonemcp/open-url.tmp && mv /root/.phonemcp/open-url.tmp /root/.phonemcp/open-url"))
    }

    @Test fun botEnvFileHasSettingsAndValidatesInput() {
        val token = "A".repeat(24) + ".abcdef." + "b".repeat(27)
        val env = BotSetup.parseEnv(BotSetup.envFile(token, "123456789012345678", ""))
        assertEquals(token, env["DISCORD_TOKEN"])
        assertEquals("123456789012345678", env["ALLOWED_USER_ID"])
        assertEquals("", env["CHANNEL_ID"])
        assertEquals("/opt/claude-pinned/node_modules/.bin/claude", env["CLAUDE_BIN"])
        assertEquals("mcp__phone,WebSearch,WebFetch", env["ALLOWED_TOOLS"])
        assertFalse(BotSetup.isTokenShape("not a token"))
        assertFalse(BotSetup.isId("12345"))
        assertTrue(runCatching { BotSetup.envFile("bad", "123456789012345678", "") }.isFailure)
    }

    @Test fun botRunCommandReadsTheTokenFromItsFileNotTheCommandLine() {
        val cmd = BotSetup.runCommand(8765).last()
        assertTrue(cmd.contains("PHONE_MCP_URL=http://127.0.0.1:8765/mcp"))
        assertTrue(cmd.contains("PHONE_MCP_TOKEN=\"\$(cat /root/.phonemcp/token)\""))
        assertTrue(cmd.endsWith("exec node index.mjs"))
        assertTrue(cmd.contains("echo \$\$ > /root/.phonemcp/bot.pid && "))
        assertTrue(BotSetup.INSTALL_COMMAND.startsWith("cd /root/phone-agent-bot && ("))
    }

    @Test fun claudeIsPinnedToTheKnownGoodVersion() {
        assertTrue(SetupSteps.Ai.CLAUDE.installCommand.contains("@anthropic-ai/claude-code@2.1.350"))
    }

    @Test fun hostModeDropsSpecialBitsAndKeepsOwnerAccess() {
        assertEquals(0x1ED, RootfsEntries.hostMode(0x9ED, isDirectory = false)) // 04755 -> 0755
        assertEquals(0x1C0 or 0x16D, RootfsEntries.hostMode(0x16D, isDirectory = true)) // 0555 dir -> 0755
        assertEquals(0x1A4, RootfsEntries.hostMode(0x124, isDirectory = false)) // 0444 -> 0644
    }
}
