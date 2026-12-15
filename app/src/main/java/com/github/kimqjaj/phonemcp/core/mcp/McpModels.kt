package com.github.kimqjaj.phonemcp.core.mcp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class ToolDefinition(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val title: String? = null,
    /** MCP tool annotations, e.g. readOnlyHint. */
    val annotations: JsonObject? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("name", name)
        if (title != null) put("title", title)
        put("description", description)
        put("inputSchema", inputSchema)
        if (annotations != null) put("annotations", annotations)
    }
}

sealed interface ToolContent {
    fun toJson(): JsonObject

    data class Text(val text: String) : ToolContent {
        override fun toJson() = buildJsonObject {
            put("type", "text")
            put("text", text)
        }
    }

    /** [data] is base64 encoded. */
    data class Image(val data: String, val mimeType: String) : ToolContent {
        override fun toJson() = buildJsonObject {
            put("type", "image")
            put("data", data)
            put("mimeType", mimeType)
        }
    }
}

data class ToolResult(val content: List<ToolContent>, val isError: Boolean = false) {
    companion object {
        fun text(text: String) = ToolResult(listOf(ToolContent.Text(text)))
        fun error(text: String) = ToolResult(listOf(ToolContent.Text(text)), isError = true)
    }

    /** First text content, or empty. */
    val firstText: String get() = content.filterIsInstance<ToolContent.Text>().firstOrNull()?.text.orEmpty()
}

/** Errors that a tool reports to the model as an isError result (bad arguments, stale ids...). */
class ToolException(message: String) : Exception(message)

interface ToolProvider {
    fun listTools(): List<ToolDefinition>

    /** Throws [ToolException] for user-facing errors. Returning normally means the call ran. */
    suspend fun callTool(name: String, arguments: JsonObject): ToolResult
}

data class ServerInfo(val name: String, val version: String, val instructions: String? = null)

/** Notified after every tools/call. */
fun interface ToolCallListener {
    fun onToolCall(name: String, arguments: JsonObject, result: ToolResult, durationMs: Long)
}
