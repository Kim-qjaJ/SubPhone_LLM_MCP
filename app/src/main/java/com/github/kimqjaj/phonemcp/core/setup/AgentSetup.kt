package com.github.kimqjaj.phonemcp.core.setup

/** Links and commands for the "PC 없이 쓰기" setup (Termux + Claude Code + Discord bot on this phone). */
object AgentSetup {
    const val TERMUX_PACKAGE = "com.termux"
    const val TERMUX_BOOT_PACKAGE = "com.termux.boot"

    // GitHub builds: Termux and its plugins must come from the same source (same signing key).
    const val TERMUX_RELEASES = "https://github.com/termux/termux-app/releases/latest"
    const val TERMUX_BOOT_RELEASES = "https://github.com/termux/termux-boot/releases/latest"
    const val GUIDE_URL = "https://github.com/Kim-qjaJ/SubPhone_LLM_MCP/blob/main/bot/README.md"

    const val INSTALL_SCRIPT_URL = "https://raw.githubusercontent.com/Kim-qjaJ/SubPhone_LLM_MCP/main/setup/install.sh"

    /**
     * Pasted into Termux. Downloads the script to a file first instead of `curl | bash`,
     * because the script asks questions and needs stdin to stay the keyboard.
     */
    fun installCommand(scriptUrl: String = INSTALL_SCRIPT_URL): String =
        "curl -fsSL $scriptUrl -o ~/phone-setup.sh && bash ~/phone-setup.sh"
}
