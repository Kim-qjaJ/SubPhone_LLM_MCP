package com.github.kimqjaj.phonemcp.core.log

import com.github.kimqjaj.phonemcp.core.mcp.ToolCallListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class LogEntry(
    val timeMillis: Long,
    /** Tool name, or an event such as "auth". */
    val name: String,
    val success: Boolean,
    val summary: String,
    val durationMs: Long = 0,
)

/** Keeps the most recent [capacity] entries, newest first. Thread-safe. */
class RequestLog(
    private val capacity: Int = 50,
    private val clock: () -> Long = System::currentTimeMillis,
) : ToolCallListener {
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries

    fun add(name: String, success: Boolean, summary: String, durationMs: Long = 0) {
        val e = LogEntry(clock(), name, success, summary.take(SUMMARY_MAX), durationMs)
        _entries.update { (listOf(e) + it).take(capacity) }
    }

    fun clear() = _entries.update { emptyList() }

    override fun onToolCall(name: String, arguments: JsonObject, result: com.github.kimqjaj.phonemcp.core.mcp.ToolResult, durationMs: Long) {
        add(name, !result.isError, summarize(name, arguments, result.firstText), durationMs)
    }

    companion object {
        const val SUMMARY_MAX = 120

        /**
         * One-line summary. Never includes the text typed by type_text (only its length),
         * and never includes screen content after the first line.
         */
        fun summarize(name: String, arguments: JsonObject, resultText: String): String {
            val firstLine = resultText.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
            if (name == "type_text") {
                val len = (arguments["text"] as? JsonPrimitive)?.contentOrNull?.length ?: 0
                val status = if (firstLine.startsWith("Error", ignoreCase = true)) firstLine else "typed"
                return "text length=$len · ${status.take(60)}"
            }
            return firstLine.take(SUMMARY_MAX)
        }
    }
}
