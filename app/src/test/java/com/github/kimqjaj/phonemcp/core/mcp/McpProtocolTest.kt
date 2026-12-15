package com.github.kimqjaj.phonemcp.core.mcp

import com.github.kimqjaj.phonemcp.core.jsonrpc.ErrorCodes
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class McpProtocolTest {

    private class FakeTools : ToolProvider {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        override fun listTools() = listOf(
            ToolDefinition("echo", "Echo", buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("object")) }),
            ToolDefinition("boom", "Throws", JsonObject(emptyMap())),
            ToolDefinition("bad", "Bad args", JsonObject(emptyMap())),
            ToolDefinition("slow", "Slow", JsonObject(emptyMap())),
        )

        override suspend fun callTool(name: String, arguments: JsonObject): ToolResult {
            calls += name to arguments
            return when (name) {
                "echo" -> ToolResult.text("echo:${arguments["v"]?.jsonPrimitive?.content}")
                "boom" -> throw IllegalStateException("kaboom")
                "bad" -> throw ToolException("x is required")
                "slow" -> { delay(60_000); ToolResult.text("never") }
                else -> error("unexpected")
            }
        }
    }

    private val tools = FakeTools()
    private val logged = mutableListOf<String>()
    private val protocol = McpProtocol(
        ServerInfo("phone-mcp", "test", "use get_screen"),
        tools,
        toolTimeoutMs = 1_000,
        listener = { name, _, result, _ -> logged += "$name:${result.isError}" },
    )

    private fun req(body: String, vararg headers: Pair<String, String>) = McpHttpRequest(headers.toMap(), body)

    private fun modern(id: Int, method: String, params: String = "", vararg extra: Pair<String, String>): McpHttpRequest {
        val p = """{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}${if (params.isNotEmpty()) ",$params" else ""}}"""
        return req(
            """{"jsonrpc":"2.0","id":$id,"method":"$method","params":$p}""",
            "MCP-Protocol-Version" to "2026-07-28",
            "Mcp-Method" to method,
            *extra,
        )
    }

    private fun JsonObject.errorCode() = this["error"]!!.jsonObject["code"]!!.jsonPrimitive.int
    private fun JsonObject.result() = this["result"]!!.jsonObject

    // --- legacy era ---

    @Test fun initializeEchoesSupportedLegacyVersion() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"c","version":"1"}}}"""))
        assertEquals(200, r.status)
        val res = r.body!!.result()
        assertEquals("2025-06-18", res["protocolVersion"]!!.jsonPrimitive.content)
        assertEquals("phone-mcp", res["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertTrue(res["capabilities"]!!.jsonObject.containsKey("tools"))
        assertEquals("use get_screen", res["instructions"]!!.jsonPrimitive.content)
        assertNull(res["resultType"])
    }

    @Test fun initializeWithUnknownVersionOffersLatestLegacy() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2099-01-01"}}"""))
        assertEquals("2025-11-25", r.body!!.result()["protocolVersion"]!!.jsonPrimitive.content)
    }

    @Test fun initializedNotificationReturns202() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","method":"notifications/initialized"}""", "MCP-Protocol-Version" to "2025-11-25"))
        assertEquals(202, r.status)
        assertNull(r.body)
    }

    @Test fun legacyToolsListWithoutHeaderIsAccepted() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":"a","method":"tools/list"}"""))
        assertEquals(200, r.status)
        assertEquals(4, r.body!!.result()["tools"]!!.jsonArray.size)
        assertEquals("a", r.body!!["id"]!!.jsonPrimitive.content)
    }

    @Test fun legacyUnsupportedHeaderVersionIs400() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""", "MCP-Protocol-Version" to "1999-01-01"))
        assertEquals(400, r.status)
        assertEquals(ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION, r.body!!.errorCode())
    }

    @Test fun legacyUnknownMethodIsMethodNotFound() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":1,"method":"resources/list"}"""))
        assertEquals(200, r.status)
        assertEquals(ErrorCodes.METHOD_NOT_FOUND, r.body!!.errorCode())
    }

    @Test fun ping() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":7,"method":"ping"}"""))
        assertEquals(JsonObject(emptyMap()), r.body!!.result())
    }

    // --- JSON-RPC errors ---

    @Test fun parseError() = runTest {
        val r = protocol.handle(req("{not json"))
        assertEquals(400, r.status)
        assertEquals(ErrorCodes.PARSE_ERROR, r.body!!.errorCode())
    }

    @Test fun batchRejected() = runTest {
        val r = protocol.handle(req("""[{"jsonrpc":"2.0","id":1,"method":"ping"}]"""))
        assertEquals(ErrorCodes.INVALID_REQUEST, r.body!!.errorCode())
    }

    @Test fun missingJsonrpcVersionIsInvalidRequest() = runTest {
        val r = protocol.handle(req("""{"id":1,"method":"ping"}"""))
        assertEquals(ErrorCodes.INVALID_REQUEST, r.body!!.errorCode())
    }

    @Test fun nonObjectParamsIsInvalidParams() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":1,"method":"tools/list","params":[1]}"""))
        assertEquals(ErrorCodes.INVALID_PARAMS, r.body!!.errorCode())
    }

    @Test fun unknownToolIsInvalidParams() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"nope"}}"""))
        assertEquals(ErrorCodes.INVALID_PARAMS, r.body!!.errorCode())
    }

    // --- tools/call ---

    @Test fun toolCallReturnsContent() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"echo","arguments":{"v":"hi"}}}"""))
        val res = r.body!!.result()
        assertEquals(false, res["isError"]!!.jsonPrimitive.boolean)
        assertEquals("echo:hi", res["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(listOf("echo:false"), logged)
    }

    @Test fun toolExceptionBecomesIsErrorResult() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"boom"}}"""))
        assertEquals(200, r.status)
        val res = r.body!!.result()
        assertEquals(true, res["isError"]!!.jsonPrimitive.boolean)
        assertTrue(res["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.contains("kaboom"))
    }

    @Test fun toolArgumentErrorBecomesIsErrorResult() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"bad","arguments":{}}}"""))
        val res = r.body!!.result()
        assertEquals(true, res["isError"]!!.jsonPrimitive.boolean)
        assertEquals("x is required", res["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test fun toolTimeoutBecomesIsErrorResult() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"slow"}}"""))
        val res = r.body!!.result()
        assertEquals(true, res["isError"]!!.jsonPrimitive.boolean)
        assertTrue(res["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.contains("timed out"))
    }

    // --- modern era (2026-07-28) ---

    @Test fun modernDiscover() = runTest {
        val r = protocol.handle(modern(1, "server/discover"))
        assertEquals(200, r.status)
        val res = r.body!!.result()
        assertEquals("2026-07-28", res["supportedVersions"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("complete", res["resultType"]!!.jsonPrimitive.content)
        assertEquals("phone-mcp", res["_meta"]!!.jsonObject["io.modelcontextprotocol/serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test fun modernToolsListHasResultType() = runTest {
        val res = protocol.handle(modern(2, "tools/list")).body!!.result()
        assertEquals("complete", res["resultType"]!!.jsonPrimitive.content)
        assertEquals(4, res["tools"]!!.jsonArray.size)
    }

    @Test fun modernToolsCallRequiresMcpName() = runTest {
        val r = protocol.handle(modern(3, "tools/call", """"name":"echo","arguments":{"v":"x"}"""))
        assertEquals(400, r.status)
        assertEquals(ErrorCodes.HEADER_MISMATCH, r.body!!.errorCode())
    }

    @Test fun modernToolsCallWithHeaders() = runTest {
        val r = protocol.handle(modern(3, "tools/call", """"name":"echo","arguments":{"v":"x"}""", "Mcp-Name" to "echo"))
        assertEquals(200, r.status)
        assertEquals("complete", r.body!!.result()["resultType"]!!.jsonPrimitive.content)
    }

    @Test fun modernBase64HeaderValueDecoded() = runTest {
        val enc = "=?base64?" + java.util.Base64.getEncoder().encodeToString("echo".toByteArray()) + "?="
        val r = protocol.handle(modern(3, "tools/call", """"name":"echo"""", "Mcp-Name" to enc))
        assertEquals(200, r.status)
    }

    @Test fun modernMissingVersionHeaderIsMismatch() = runTest {
        val r = protocol.handle(req(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}}""",
            "Mcp-Method" to "tools/list",
        ))
        assertEquals(400, r.status)
        assertEquals(ErrorCodes.HEADER_MISMATCH, r.body!!.errorCode())
    }

    @Test fun modernMethodHeaderMismatch() = runTest {
        val r = protocol.handle(req(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}}""",
            "MCP-Protocol-Version" to "2026-07-28", "Mcp-Method" to "ping",
        ))
        assertEquals(ErrorCodes.HEADER_MISMATCH, r.body!!.errorCode())
    }

    @Test fun modernUnsupportedVersionListsSupported() = runTest {
        val r = protocol.handle(req(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2030-01-01"}}}""",
            "MCP-Protocol-Version" to "2030-01-01", "Mcp-Method" to "tools/list",
        ))
        assertEquals(400, r.status)
        assertEquals(ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION, r.body!!.errorCode())
        val supported = r.body!!["error"]!!.jsonObject["data"]!!.jsonObject["supported"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue("2026-07-28" in supported)
    }

    @Test fun modernUnknownMethodIs404() = runTest {
        val r = protocol.handle(modern(1, "resources/list"))
        assertEquals(404, r.status)
        assertEquals(ErrorCodes.METHOD_NOT_FOUND, r.body!!.errorCode())
    }

    @Test fun modernHeaderWithoutMetaIsMismatch() = runTest {
        val r = protocol.handle(req("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""", "MCP-Protocol-Version" to "2026-07-28"))
        assertEquals(400, r.status)
        assertEquals(ErrorCodes.HEADER_MISMATCH, r.body!!.errorCode())
    }

    @Test fun headerNamesAreCaseInsensitive() = runTest {
        val r = protocol.handle(McpHttpRequest(
            mapOf("mcp-protocol-version" to "2026-07-28", "MCP-METHOD" to "ping"),
            """{"jsonrpc":"2.0","id":1,"method":"ping","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}}""",
        ))
        assertEquals(200, r.status)
    }
}
