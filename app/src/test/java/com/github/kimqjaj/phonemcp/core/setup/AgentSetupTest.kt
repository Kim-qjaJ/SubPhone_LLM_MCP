package com.github.kimqjaj.phonemcp.core.setup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class AgentSetupTest {
    @Test
    fun installCommandSavesTheScriptBeforeRunningItSoPromptsCanReadTheKeyboard() {
        val cmd = AgentSetup.installCommand("https://example.com/i.sh")
        assertEquals("curl -fsSL https://example.com/i.sh -o ~/phone-setup.sh && bash ~/phone-setup.sh", cmd)
        assertFalse("| bash" in cmd)
    }

    @Test
    fun defaultCommandPointsAtTheRepoScript() {
        assertEquals(
            "curl -fsSL ${AgentSetup.INSTALL_SCRIPT_URL} -o ~/phone-setup.sh && bash ~/phone-setup.sh",
            AgentSetup.installCommand(),
        )
    }
}
