package com.github.kimqjaj.phonemcp.core.log

import com.github.kimqjaj.phonemcp.core.mcp.ToolResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RequestLogTest {
    @Test fun keepsNewestFirstWithCapacity() {
        val log = RequestLog(capacity = 3, clock = { 0 })
        repeat(5) { log.add("t$it", true, "s$it") }
        assertEquals(listOf("t4", "t3", "t2"), log.entries.value.map { it.name })
    }

    @Test fun typeTextNeverLogsTypedContent() {
        val log = RequestLog()
        val secret = "my secret password 123"
        log.onToolCall(
            "type_text",
            buildJsonObject { put("text", JsonPrimitive(secret)) },
            ToolResult.text("Typed into [3] EditText \"$secret\"\n[package: x]"),
            10,
        )
        val e = log.entries.value.single()
        assertFalse(e.summary.contains("secret"))
        assertTrue(e.summary.contains("length=${secret.length}"))
    }

    @Test fun summaryIsFirstLineAndTruncated() {
        val s = RequestLog.summarize("tap", buildJsonObject { }, "\nTapped [5]\n[package: a]\n[1] Button")
        assertEquals("Tapped [5]", s)
        assertEquals(RequestLog.SUMMARY_MAX, RequestLog.summarize("x", buildJsonObject { }, "a".repeat(500)).length)
    }
}
