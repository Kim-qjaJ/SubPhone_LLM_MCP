package com.github.kimqjaj.phonemcp.server

import com.github.kimqjaj.phonemcp.core.log.RequestLog
import com.github.kimqjaj.phonemcp.core.mcp.McpProtocol
import com.github.kimqjaj.phonemcp.core.mcp.ServerInfo
import com.github.kimqjaj.phonemcp.core.mcp.ToolDefinition
import com.github.kimqjaj.phonemcp.core.mcp.ToolProvider
import com.github.kimqjaj.phonemcp.core.mcp.ToolResult
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class McpHttpServerTest {
    private val token = "test-token-0123456789"
    private val log = RequestLog()

    private val tools = object : ToolProvider {
        override fun listTools() = listOf(ToolDefinition("ping_tool", "test", JsonObject(emptyMap())))
        override suspend fun callTool(name: String, arguments: JsonObject) = ToolResult.text("pong")
    }

    private fun ApplicationTestBuilder.setup() {
        application {
            mcpModule(
                McpServerConfig(
                    protocol = McpProtocol(ServerInfo("phone-mcp", "test"), tools, listener = log),
                    token = { token },
                    log = log,
                ),
            )
        }
    }

    private suspend fun ApplicationTestBuilder.rpc(body: String, auth: String? = "Bearer $token", vararg headers: Pair<String, String>): HttpResponse =
        client.post("/mcp") {
            if (auth != null) header(HttpHeaders.Authorization, auth)
            headers.forEach { (k, v) -> header(k, v) }
            header(HttpHeaders.Accept, "application/json, text/event-stream")
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private suspend fun HttpResponse.json() = Json.parseToJsonElement(bodyAsText()).jsonObject

    private val initBody = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}"""

    @Test fun missingTokenIs401() = testApplication {
        setup()
        val r = rpc(initBody, auth = null)
        assertEquals(HttpStatusCode.Unauthorized, r.status)
        assertEquals("Bearer", r.headers[HttpHeaders.WWWAuthenticate])
        assertEquals("auth", log.entries.value.first().name)
    }

    @Test fun wrongTokenIs401() = testApplication {
        setup()
        assertEquals(HttpStatusCode.Unauthorized, rpc(initBody, auth = "Bearer nope").status)
        assertEquals(HttpStatusCode.Unauthorized, rpc(initBody, auth = "Basic $token").status)
    }

    @Test fun getWithoutTokenIs401AndWithTokenIs405() = testApplication {
        setup()
        assertEquals(HttpStatusCode.Unauthorized, client.get("/mcp").status)
        val r = client.get("/mcp") { header(HttpHeaders.Authorization, "Bearer $token") }
        assertEquals(HttpStatusCode.MethodNotAllowed, r.status)
        assertEquals("POST", r.headers[HttpHeaders.Allow])
        assertEquals(HttpStatusCode.MethodNotAllowed, client.delete("/mcp") { header(HttpHeaders.Authorization, "Bearer $token") }.status)
    }

    @Test fun initialize() = testApplication {
        setup()
        val r = rpc(initBody)
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue(r.headers[HttpHeaders.ContentType]!!.startsWith("application/json"))
        assertEquals(null, r.headers["Mcp-Session-Id"])
        val res = r.json()["result"]!!.jsonObject
        assertEquals("2025-11-25", res["protocolVersion"]!!.jsonPrimitive.content)
    }

    @Test fun initializedNotificationIs202() = testApplication {
        setup()
        val r = rpc("""{"jsonrpc":"2.0","method":"notifications/initialized"}""", "Bearer $token", "MCP-Protocol-Version" to "2025-11-25")
        assertEquals(HttpStatusCode.Accepted, r.status)
        assertEquals("", r.bodyAsText())
    }

    @Test fun toolsListLegacyAndModern() = testApplication {
        setup()
        val legacy = rpc("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""", "Bearer $token", "MCP-Protocol-Version" to "2025-11-25")
        assertEquals("ping_tool", legacy.json()["result"]!!.jsonObject["tools"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content)

        val modern = rpc(
            """{"jsonrpc":"2.0","id":3,"method":"tools/list","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}}""",
            "Bearer $token", "MCP-Protocol-Version" to "2026-07-28", "Mcp-Method" to "tools/list",
        )
        assertEquals(HttpStatusCode.OK, modern.status)
        assertEquals("complete", modern.json()["result"]!!.jsonObject["resultType"]!!.jsonPrimitive.content)
    }

    @Test fun toolCallIsLogged() = testApplication {
        setup()
        val r = rpc("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"ping_tool","arguments":{}}}""")
        assertEquals(HttpStatusCode.OK, r.status)
        val e = log.entries.value.first()
        assertEquals("ping_tool", e.name)
        assertEquals("pong", e.summary)
    }

    @Test fun malformedJsonIs400ParseError() = testApplication {
        setup()
        val r = rpc("{oops")
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertEquals(-32700, r.json()["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun invalidRequestIs400() = testApplication {
        setup()
        val r = rpc("""{"jsonrpc":"1.0","id":1,"method":"ping"}""")
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertEquals(-32600, r.json()["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun unknownMethodIsMethodNotFound() = testApplication {
        setup()
        val r = rpc("""{"jsonrpc":"2.0","id":1,"method":"nope/x"}""")
        assertEquals(-32601, r.json()["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun rebindingOriginIs403() = testApplication {
        setup()
        val r = rpc(initBody, "Bearer $token", HttpHeaders.Origin to "http://evil.example.com:8765")
        assertEquals(HttpStatusCode.Forbidden, r.status)
        val ok = rpc(initBody, "Bearer $token", HttpHeaders.Origin to "http://192.168.0.10:8765")
        assertEquals(HttpStatusCode.OK, ok.status)
    }
}
