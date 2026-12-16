package com.github.kimqjaj.phonemcp.core.linux

/**
 * Lets CLIs inside Ubuntu open links (login pages) in the Android browser: a tiny `xdg-open`
 * writes the URL to [REQUEST_FILE], which the app watches. Also finds links in terminal output
 * for the "열기" button when a CLI only prints them.
 */
object UrlOpener {
    const val DIR = "/root/.phonemcp"
    const val REQUEST_NAME = "open-url"
    const val REQUEST_FILE = "$DIR/$REQUEST_NAME"
    const val SHIM_PATH = "/usr/local/bin/xdg-open"

    /** Written to [SHIM_PATH]; also used as $BROWSER. Atomic rename so the app never reads half a URL. */
    val SHIM = """
        #!/bin/sh
        # Written by the Phone MCP app: hands the link to the app, which opens it in the Android browser.
        [ -n "${'$'}1" ] || exit 1
        mkdir -p $DIR
        printf '%s\n' "${'$'}1" > $REQUEST_FILE.tmp && mv $REQUEST_FILE.tmp $REQUEST_FILE
    """.trimIndent() + "\n"

    private val URL = Regex("""https?://[^\s"'<>`]+""")

    /** Only web links may be opened; anything else (intent:, file:, javascript:) is refused. */
    fun isOpenable(url: String): Boolean =
        url.length <= 4096 && Regex("""^https?://[^\s/]+(/\S*)?$""").matches(url)

    /** The last web link in the last [tailLines] lines of terminal output, without trailing punctuation. */
    fun lastUrl(transcript: String, tailLines: Int = 40): String? {
        val tail = transcript.lines().takeLast(tailLines).joinToString("\n")
        return URL.findAll(tail).lastOrNull()?.value?.trimEnd('.', ',', ')', ']', ';', ':')?.takeIf(::isOpenable)
    }
}
