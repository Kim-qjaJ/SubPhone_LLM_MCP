package com.github.kimqjaj.phonemcp.core.mcp

import com.github.kimqjaj.phonemcp.core.jsonrpc.ErrorCodes
import com.github.kimqjaj.phonemcp.core.jsonrpc.JsonRpc
import com.github.kimqjaj.phonemcp.core.jsonrpc.JsonRpcException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

/** Transport-independent view of one POST to the MCP endpoint. Header names are matched case-insensitively. */
class McpHttpRequest(headers: Map<String, String>, val body: String) {
    private val headers = headers.mapKeys { it.key.lowercase() }
    fun header(name: String): String? = headers[name.lowercase()]
}

/** [body] null means an empty body (202 Accepted). */
data class McpHttpResponse(val status: Int, val body: JsonObject?)

/**
 * MCP over Streamable HTTP, POST only, JSON responses only.
 *
 * Dual-era, as allowed by the 2026-07-28 spec:
 * - A request carrying `_meta["io.modelcontextprotocol/protocolVersion"]` is served statelessly
 *   under the modern rules (required MCP-Protocol-Version / Mcp-Method / Mcp-Name headers).
 * - `initialize` and requests without that `_meta` key use legacy (2025-xx) semantics.
 *   No session ids are minted; an incoming Mcp-Session-Id is ignored.
 */
class McpProtocol(
    private val serverInfo: ServerInfo,
    private val tools: ToolProvider,
    private val toolTimeoutMs: Long = 30_000,
    private val listener: ToolCallListener? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val MODERN_VERSION = "2026-07-28"
        val LEGACY_VERSIONS = listOf("2025-11-25", "2025-06-18", "2025-03-26")
        val ALL_VERSIONS = listOf(MODERN_VERSION) + LEGACY_VERSIONS

        /** Assumed when a legacy request has no MCP-Protocol-Version header (spec allows this). */
        const val DEFAULT_LEGACY_VERSION = "2025-03-26"

        const val META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion"
        const val META_SERVER_INFO = "io.modelcontextprotocol/serverInfo"

        const val HEADER_PROTOCOL_VERSION = "MCP-Protocol-Version"
        const val HEADER_METHOD = "Mcp-Method"
        const val HEADER_NAME = "Mcp-Name"

        private val json = Json { ignoreUnknownKeys = true }

        /** Decodes the `=?base64?...?=` sentinel form used for non-ASCII header values. */
        fun decodeHeaderValue(value: String): String {
            if (value.startsWith("=?base64?") && value.endsWith("?=")) {
                val encoded = value.removePrefix("=?base64?").removeSuffix("?=")
                return runCatching { String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) }
                    .getOrDefault(value)
            }
            return value
        }
    }

    private enum class Era { MODERN, LEGACY }

    suspend fun handle(request: McpHttpRequest): McpHttpResponse {
        val element = try {
            json.parseToJsonElement(request.body)
        } catch (e: SerializationException) {
            return errorResponse(null, JsonRpcException(ErrorCodes.PARSE_ERROR, "Parse error", httpStatus = 400))
        } catch (e: IllegalArgumentException) {
            return errorResponse(null, JsonRpcException(ErrorCodes.PARSE_ERROR, "Parse error", httpStatus = 400))
        }

        val msg = element as? JsonObject
            ?: return errorResponse(
                null,
                JsonRpcException(
                    ErrorCodes.INVALID_REQUEST,
                    if (element is JsonArray) "Batch requests are not supported" else "Invalid Request",
                    httpStatus = 400,
                ),
            )

        val id = msg["id"]
        val idValid = id == null || (id is JsonPrimitive && id !is JsonNull)
        val method = (msg["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if ((msg["jsonrpc"] as? JsonPrimitive)?.contentOrNull != JsonRpc.VERSION || method == null || !idValid) {
            // A response object from the client (no method, has result/error) is accepted and ignored.
            if (method == null && id != null && (msg.containsKey("result") || msg.containsKey("error"))) {
                return McpHttpResponse(202, null)
            }
            return errorResponse(id, JsonRpcException(ErrorCodes.INVALID_REQUEST, "Invalid Request", httpStatus = 400))
        }

        val params = msg["params"]
        if (params != null && params !is JsonObject) {
            return errorResponse(id, JsonRpcException(ErrorCodes.INVALID_PARAMS, "params must be an object"))
        }
        val paramsObj = params ?: JsonObject(emptyMap())

        // Notifications: nothing to do server-side (notifications/initialized, cancelled...).
        if (id == null) return McpHttpResponse(202, null)

        return try {
            val era = validateEra(request, method, paramsObj)
            val result = dispatch(era, method, paramsObj)
            McpHttpResponse(200, JsonRpc.result(id, result))
        } catch (e: JsonRpcException) {
            errorResponse(id, e)
        }
    }

    private fun errorResponse(id: JsonElement?, e: JsonRpcException) =
        McpHttpResponse(e.httpStatus, JsonRpc.error(id, e.code, e.message, e.data))

    private fun headerMismatch(detail: String) =
        JsonRpcException(ErrorCodes.HEADER_MISMATCH, "Header mismatch: $detail", httpStatus = 400)

    private fun unsupportedVersion(requested: String?) = JsonRpcException(
        ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION,
        "Unsupported protocol version",
        data = buildJsonObject {
            putJsonArray("supported") { ALL_VERSIONS.forEach { add(it) } }
            put("requested", requested)
        },
        httpStatus = 400,
    )

    private fun validateEra(request: McpHttpRequest, method: String, params: JsonObject): Era {
        val headerVersion = request.header(HEADER_PROTOCOL_VERSION)?.trim()
        val meta = params["_meta"] as? JsonObject
        val metaVersion = (meta?.get(META_PROTOCOL_VERSION) as? JsonPrimitive)?.contentOrNull

        if (method == "initialize") return Era.LEGACY

        if (metaVersion == null) {
            // Legacy request. Header absent → 2025-03-26 client.
            if (headerVersion != null && headerVersion !in LEGACY_VERSIONS) {
                if (headerVersion == MODERN_VERSION) {
                    throw headerMismatch("$HEADER_PROTOCOL_VERSION is $MODERN_VERSION but _meta has no protocol version")
                }
                throw unsupportedVersion(headerVersion)
            }
            return Era.LEGACY
        }

        if (headerVersion == null) throw headerMismatch("missing $HEADER_PROTOCOL_VERSION")
        if (headerVersion != metaVersion) {
            throw headerMismatch("$HEADER_PROTOCOL_VERSION '$headerVersion' != _meta '$metaVersion'")
        }
        if (metaVersion != MODERN_VERSION) throw unsupportedVersion(metaVersion)

        val headerMethod = request.header(HEADER_METHOD)?.let(::decodeHeaderValue)
            ?: throw headerMismatch("missing $HEADER_METHOD")
        if (headerMethod != method) throw headerMismatch("$HEADER_METHOD '$headerMethod' != method '$method'")

        if (method == "tools/call") {
            val name = (params["name"] as? JsonPrimitive)?.contentOrNull
            val headerName = request.header(HEADER_NAME)?.let(::decodeHeaderValue)
                ?: throw headerMismatch("missing $HEADER_NAME")
            if (headerName != name) throw headerMismatch("$HEADER_NAME '$headerName' != params.name '$name'")
        }
        return Era.MODERN
    }

    private fun capabilities() = buildJsonObject {
        putJsonObject("tools") { put("listChanged", false) }
    }

    private fun serverInfoJson() = buildJsonObject {
        put("name", serverInfo.name)
        put("version", serverInfo.version)
    }

    private suspend fun dispatch(era: Era, method: String, params: JsonObject): JsonObject {
        val result = when (method) {
            "initialize" -> initialize(params)
            "server/discover" -> buildJsonObject {
                putJsonArray("supportedVersions") { add(MODERN_VERSION) }
                put("capabilities", capabilities())
                if (serverInfo.instructions != null) put("instructions", serverInfo.instructions)
                putJsonObject("_meta") { put(META_SERVER_INFO, serverInfoJson()) }
            }
            "ping" -> JsonObject(emptyMap())
            "tools/list" -> buildJsonObject {
                putJsonArray("tools") { tools.listTools().forEach { add(it.toJson()) } }
            }
            "tools/call" -> callTool(params)
            else -> throw JsonRpcException(
                ErrorCodes.METHOD_NOT_FOUND,
                "Method not found: $method",
                httpStatus = if (era == Era.MODERN) 404 else 200,
            )
        }
        return if (era == Era.MODERN) JsonObject(result + ("resultType" to JsonPrimitive("complete"))) else result
    }

    private fun initialize(params: JsonObject): JsonObject {
        val requested = (params["protocolVersion"] as? JsonPrimitive)?.contentOrNull
        // Legacy negotiation: echo the requested version if supported, else offer our latest legacy one.
        val version = if (requested in LEGACY_VERSIONS) requested!! else LEGACY_VERSIONS.first()
        return buildJsonObject {
            put("protocolVersion", version)
            put("capabilities", capabilities())
            put("serverInfo", serverInfoJson())
            if (serverInfo.instructions != null) put("instructions", serverInfo.instructions)
        }
    }

    private suspend fun callTool(params: JsonObject): JsonObject {
        val name = (params["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw JsonRpcException(ErrorCodes.INVALID_PARAMS, "params.name (string) is required")
        if (tools.listTools().none { it.name == name }) {
            throw JsonRpcException(ErrorCodes.INVALID_PARAMS, "Unknown tool: $name")
        }
        val args = when (val a = params["arguments"]) {
            null, JsonNull -> JsonObject(emptyMap())
            is JsonObject -> a
            else -> throw JsonRpcException(ErrorCodes.INVALID_PARAMS, "params.arguments must be an object")
        }

        val start = clock()
        val result = try {
            withTimeoutOrNull(toolTimeoutMs) { tools.callTool(name, args) }
                ?: ToolResult.error("Tool '$name' timed out after ${toolTimeoutMs}ms")
        } catch (e: ToolException) {
            ToolResult.error(e.message ?: "Tool error")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.error("Tool '$name' failed: ${e::class.simpleName}: ${e.message}")
        }
        try {
            listener?.onToolCall(name, args, result, clock() - start)
        } catch (_: Exception) {
            // logging must never break a tool call
        }

        return buildJsonObject {
            putJsonArray("content") { result.content.forEach { add(it.toJson()) } }
            put("isError", result.isError)
        }
    }
}
