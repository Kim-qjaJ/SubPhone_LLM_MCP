package com.github.kimqjaj.phonemcp.core.linux

/**
 * Commands the "간편 설치" screen types into the in-app terminal, and how it tells that a
 * command finished.
 */
object SetupSteps {
    /** Verified under proot (2.1.347~2.1.348 crashed in -p mode; 2.1.349+ works). Auto-update stays off. */
    const val CLAUDE_VERSION = "2.1.350"
    const val CLAUDE_DIR = "/opt/claude-pinned"
    const val CLAUDE_BIN = "$CLAUDE_DIR/node_modules/.bin/claude"

    const val BASE_PACKAGES =
        "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends " +
            "nodejs npm ca-certificates curl"

    /**
     * [installedMarker] / [loginMarker]: guest paths that exist once the CLI is installed / logged in
     * (checked on the phone: each CLI writes its credentials there after a successful login).
     */
    enum class Ai(
        val label: String,
        val installCommand: String,
        val loginCommand: String,
        val checkCommand: String,
        val installedMarker: String,
        val loginMarker: String,
    ) {
        CLAUDE(
            "Claude (Claude Code)",
            npmRetry("npm install --prefix $CLAUDE_DIR --save-exact --no-fund --no-audit @anthropic-ai/claude-code@$CLAUDE_VERSION") +
                " && ln -sf $CLAUDE_BIN /usr/local/bin/claude",
            // Login only: no theme picker or folder-trust prompt like the interactive `claude` start.
            "claude auth login",
            "claude --version",
            "$CLAUDE_DIR/node_modules/@anthropic-ai/claude-code/package.json",
            "/root/.claude/.credentials.json",
        ),
        GPT(
            "GPT (Codex CLI)",
            npmRetry("npm install -g --no-fund --no-audit @openai/codex"),
            "codex login --device-auth",
            "codex --version",
            "/usr/local/lib/node_modules/@openai/codex/package.json",
            "/root/.codex/auth.json",
        ),
        GEMINI(
            "Gemini (Antigravity CLI)",
            "curl -fsSL https://antigravity.google/cli/install.sh | bash",
            "agy",
            "agy --version",
            "/root/.local/bin/agy",
            "/root/.gemini/antigravity-cli/antigravity-oauth-token-unified",
        ),
    }

    /**
     * npm under proot sometimes fails on its own cache (ENOENT rename, "Exit handler never called");
     * clearing the cache and trying again fixes it. Up to 3 tries; the exit code is the last try's.
     */
    fun npmRetry(command: String): String =
        "(for i in 1 2 3; do $command && exit 0; echo \"npm 실패, 다시 시도 (\$i/3)\"; npm cache clean --force >/dev/null 2>&1; sleep 2; done; exit 1)"

    /**
     * Appends a line that prints a completion marker with the exit code. The marker is assembled
     * by printf at run time, so the echoed command line itself never contains it.
     */
    fun withDoneMarker(command: String, id: String): String =
        "$command; printf '\\n%s%s:%d\\n' '$MARKER_HEAD' '$id' \$?"

    /** Exit code of the step [id] if its completion marker appears in [transcript], else null. */
    fun exitCode(transcript: String, id: String): Int? =
        Regex(Regex.escape("$MARKER_HEAD$id:") + "(\\d+)").findAll(transcript).lastOrNull()?.groupValues?.get(1)?.toInt()

    private const val MARKER_HEAD = "__PMCP_DONE_"
}
