package com.github.kimqjaj.phonemcp.core.linux

/**
 * The Discord bot (repo `bot/`) inside the app's Ubuntu: files come from the APK's assets,
 * settings go to an owner-only .env, and the app runs it (see linux/BotRunner).
 */
object BotSetup {
    const val DIR = "/root/phone-agent-bot"
    const val ENV_FILE = "$DIR/.env"
    const val ASSET_DIR = "bot"
    val FILES = listOf("index.mjs", "lib.mjs", "package.json")

    /** Exists once `npm install` finished. */
    const val DEPS_MARKER = "$DIR/node_modules/discord.js/package.json"

    val INSTALL_COMMAND = "cd $DIR && " + SetupSteps.npmRetry("npm install --no-fund --no-audit --omit=dev")

    const val DEVELOPER_PORTAL = "https://discord.com/developers/applications"

    /**
     * Runs the bot. The phone MCP URL and token are passed as variables at start (the token is read
     * from its owner-only file inside bash, so it never appears in a command line).
     */
    fun runCommand(port: Int): List<String> = listOf(
        "/bin/bash", "-lc",
        "cd $DIR && PHONE_MCP_URL=${McpRegistration.localUrl(port)} " +
            "PHONE_MCP_TOKEN=\"\$(cat ${McpRegistration.TOKEN_FILE})\" exec node index.mjs",
    )

    /** Discord bot tokens look like `xxxx.yyyy.zzzz` (base64url parts). */
    fun isTokenShape(token: String): Boolean =
        Regex("""^[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{20,}$""").matches(token)

    /** Discord user / channel ids are 17–20 digit snowflakes. */
    fun isId(id: String): Boolean = Regex("""^\d{17,20}$""").matches(id)

    fun envFile(token: String, userId: String, channelId: String): String {
        require(isTokenShape(token) && isId(userId) && (channelId.isEmpty() || isId(channelId)))
        return """
            # Written by the Phone MCP app (간편 설치). Owner-only.
            DISCORD_TOKEN=$token
            ALLOWED_USER_ID=$userId
            CHANNEL_ID=$channelId
            CLAUDE_BIN=${SetupSteps.CLAUDE_BIN}
            DISABLE_AUTOUPDATER=1
            GEMINI_BIN=/root/.local/bin/agy
        """.trimIndent() + "\n"
    }

    /** KEY=VALUE lines (comments and blanks ignored). */
    fun parseEnv(text: String): Map<String, String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
}
