package com.github.kimqjaj.phonemcp.core.linux

/**
 * One "MCP 등록" step for every installed AI CLI. Each CLI keeps its own MCP config, so the
 * script registers the phone server with whichever of claude / agy / codex is present.
 * The token is read from [TOKEN_FILE] (owner-only) and never printed.
 */
object McpRegistration {
    const val TOKEN_FILE = "/root/.phonemcp/token"
    const val SCRIPT_FILE = "/root/.phonemcp/register-mcp.sh"
    const val SERVER_NAME = "phone"

    fun localUrl(port: Int) = "http://127.0.0.1:$port/mcp"

    fun script(url: String): String = """
        #!/bin/bash
        # Written by the Phone MCP app. Registers the phone MCP server with every installed AI CLI.
        T=${'$'}(cat $TOKEN_FILE) || { echo "토큰 파일이 없습니다. 앱에서 다시 누르세요."; exit 1; }
        URL="$url"
        n=0
        if [ -x ${SetupSteps.CLAUDE_BIN} ]; then
          ${SetupSteps.CLAUDE_BIN} mcp remove $SERVER_NAME --scope user >/dev/null 2>&1
          if ${SetupSteps.CLAUDE_BIN} mcp add --transport http --scope user $SERVER_NAME "${'$'}URL" --header "Authorization: Bearer ${'$'}T" >/dev/null 2>&1; then
            echo "✓ Claude 등록"; n=${'$'}((n+1))
          else echo "✗ Claude 등록 실패"; fi
        fi
        if [ -x /root/.local/bin/agy ]; then
          /root/.local/bin/agy mcp remove $SERVER_NAME >/dev/null 2>&1
          if /root/.local/bin/agy mcp add --type http --header "Authorization: Bearer ${'$'}T" $SERVER_NAME "${'$'}URL" >/dev/null 2>&1; then
            echo "✓ Gemini(agy) 등록"; n=${'$'}((n+1))
          else echo "✗ Gemini(agy) 등록 실패"; fi
        fi
        if command -v codex >/dev/null 2>&1; then
          codex mcp remove $SERVER_NAME >/dev/null 2>&1
          # Codex reads the token from this variable at run time (the bot sets it).
          if codex mcp add $SERVER_NAME --url "${'$'}URL" --bearer-token-env-var PHONE_MCP_TOKEN >/dev/null 2>&1; then
            echo "✓ GPT(Codex) 등록"; n=${'$'}((n+1))
          else echo "✗ GPT(Codex) 등록 실패"; fi
        fi
        [ ${'$'}n -gt 0 ] || { echo "설치된 AI가 없습니다. 먼저 AI를 설치하세요."; exit 1; }
    """.trimIndent() + "\n"
}
