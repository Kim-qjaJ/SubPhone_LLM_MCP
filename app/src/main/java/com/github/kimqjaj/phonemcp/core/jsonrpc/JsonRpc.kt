package com.github.kimqjaj.phonemcp.core.jsonrpc

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** JSON-RPC 2.0 and MCP error codes. */
object ErrorCodes {
    const val PARSE_ERROR = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL_ERROR = -32603

    /** MCP 2026-07-28: HTTP request headers missing or not matching the body. */
    const val HEADER_MISMATCH = -32020

    /** MCP 2026-07-28: requested protocol version not supported. */
    const val UNSUPPORTED_PROTOCOL_VERSION = -32022
}

/**
 * A protocol-level failure that becomes a JSON-RPC error response.
 * [httpStatus] is the HTTP status the transport should use.
 */
class JsonRpcException(
    val code: Int,
    override val message: String,
    val data: JsonElement? = null,
    val httpStatus: Int = 200,
) : Exception(message)

object JsonRpc {
    const val VERSION = "2.0"

    fun result(id: JsonElement, result: JsonObject): JsonObject = buildJsonObject {
        put("jsonrpc", VERSION)
        put("id", id)
        put("result", result)
    }

    fun error(id: JsonElement?, code: Int, message: String, data: JsonElement? = null): JsonObject =
        buildJsonObject {
            put("jsonrpc", VERSION)
            put("id", id ?: JsonNull)
            put("error", buildJsonObject {
                put("code", code)
                put("message", message)
                if (data != null) put("data", data)
            })
        }
}
