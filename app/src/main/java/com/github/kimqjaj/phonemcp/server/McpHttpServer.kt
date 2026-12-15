package com.github.kimqjaj.phonemcp.server

import com.github.kimqjaj.phonemcp.core.jsonrpc.ErrorCodes
import com.github.kimqjaj.phonemcp.core.jsonrpc.JsonRpc
import com.github.kimqjaj.phonemcp.core.log.RequestLog
import com.github.kimqjaj.phonemcp.core.mcp.McpHttpRequest
import com.github.kimqjaj.phonemcp.core.mcp.McpProtocol
import com.github.kimqjaj.phonemcp.core.security.OriginValidator
import com.github.kimqjaj.phonemcp.core.security.TokenCompare
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing

class McpServerConfig(
    val protocol: McpProtocol,
    /** Read on every request so a regenerated token applies immediately. */
    val token: () -> String,
    val originValidator: OriginValidator = OriginValidator(),
    val log: RequestLog? = null,
    val maxBodyBytes: Long = 1_000_000,
)

fun Application.mcpModule(config: McpServerConfig) {
    routing {
        get("/") {
            call.respondText("Phone MCP server. Endpoint: POST /mcp\n", ContentType.Text.Plain)
        }
        route("/mcp") {
            handle {
                handleMcp(call, config)
            }
        }
    }
}

private suspend fun handleMcp(call: ApplicationCall, config: McpServerConfig) {
    // 1) Origin (DNS rebinding) → 403
    if (!config.originValidator.isAllowed(call.request.headers[HttpHeaders.Origin])) {
        config.log?.add("origin", false, "403 origin=${call.request.headers[HttpHeaders.Origin]?.take(60)}")
        call.respondJsonError(HttpStatusCode.Forbidden, ErrorCodes.INVALID_REQUEST, "Forbidden: invalid Origin")
        return
    }

    // 2) Bearer token → 401
    val provided = TokenCompare.bearer(call.request.headers[HttpHeaders.Authorization])
    if (!TokenCompare.matches(config.token(), provided)) {
        config.log?.add("auth", false, "401 from ${call.request.origin.remoteHost}")
        call.response.header(HttpHeaders.WWWAuthenticate, "Bearer")
        call.respondJsonError(HttpStatusCode.Unauthorized, ErrorCodes.INVALID_REQUEST, "Unauthorized: missing or invalid bearer token")
        return
    }

    // 3) Only POST. GET (SSE stream) and DELETE (session end) are not offered → 405.
    if (call.request.local.method != HttpMethod.Post) {
        call.response.header(HttpHeaders.Allow, "POST")
        call.respondText("", status = HttpStatusCode.MethodNotAllowed)
        return
    }

    val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (length != null && length > config.maxBodyBytes) {
        call.respondJsonError(HttpStatusCode.PayloadTooLarge, ErrorCodes.INVALID_REQUEST, "Request body too large")
        return
    }
    val body = call.receiveText()
    if (body.length > config.maxBodyBytes) {
        call.respondJsonError(HttpStatusCode.PayloadTooLarge, ErrorCodes.INVALID_REQUEST, "Request body too large")
        return
    }

    val headers = call.request.headers.entries().associate { it.key to it.value.joinToString(",") }
    val response = config.protocol.handle(McpHttpRequest(headers, body))
    val status = HttpStatusCode.fromValue(response.status)
    if (response.body == null) {
        call.respond(status)
    } else {
        call.respondText(response.body.toString(), ContentType.Application.Json, status)
    }
}

private suspend fun ApplicationCall.respondJsonError(status: HttpStatusCode, code: Int, message: String) {
    respondText(JsonRpc.error(null, code, message).toString(), ContentType.Application.Json, status)
}

/** Owns the CIO engine. The port is opened only between [start] and [stop]. */
class McpHttpServer(private val port: Int, private val config: McpServerConfig) {
    private var engine: EmbeddedServer<*, *>? = null

    val isRunning: Boolean get() = engine != null

    @Synchronized
    fun start() {
        if (engine != null) return
        engine = embeddedServer(CIO, port = port, host = "0.0.0.0") { mcpModule(config) }
            .also { it.start(wait = false) }
    }

    @Synchronized
    fun stop() {
        engine?.stop(gracePeriodMillis = 500, timeoutMillis = 2_000)
        engine = null
    }
}
