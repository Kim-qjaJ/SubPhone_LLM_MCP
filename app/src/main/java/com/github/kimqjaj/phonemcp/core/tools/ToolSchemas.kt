package com.github.kimqjaj.phonemcp.core.tools

import com.github.kimqjaj.phonemcp.core.mcp.ToolDefinition
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

object ToolSchemas {
    const val MAX_WAIT_MS = 10_000

    val SERVER_INSTRUCTIONS = """
        Controls an Android phone through its accessibility service.
        Workflow: call get_screen to see the current app as numbered elements, then act with tap(id), type_text, scroll, press_key or open_app.
        Action tools return the updated screen, so you rarely need to call get_screen again right after an action.
        Element ids are renumbered on every snapshot; always use ids from the most recent screen.
        Use screenshot only when the tree is empty or unclear (games, video, canvas, some web views), then act with x,y.
        For web pages prefer Chrome: its page content appears in get_screen, while Samsung Internet shows only its toolbar.
        All coordinates are real screen pixels (see device_info for resolution).
    """.trimIndent()

    private fun schema(required: List<String> = emptyList(), props: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties", props)
        if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(it) } }
        put("additionalProperties", false)
    }

    private fun JsonObjectBuilder.int(name: String, description: String, min: Int? = null, max: Int? = null, default: Int? = null) =
        putJsonObject(name) {
            put("type", "integer")
            put("description", description)
            if (min != null) put("minimum", min)
            if (max != null) put("maximum", max)
            if (default != null) put("default", default)
        }

    private fun JsonObjectBuilder.str(name: String, description: String, enum: List<String>? = null) =
        putJsonObject(name) {
            put("type", "string")
            put("description", description)
            if (enum != null) putJsonArray("enum") { enum.forEach { add(it) } }
        }

    private fun JsonObjectBuilder.bool(name: String, description: String, default: Boolean) =
        putJsonObject(name) {
            put("type", "boolean")
            put("description", description)
            put("default", default)
        }

    private fun JsonObjectBuilder.returnScreen() =
        bool("return_screen", "Return the updated screen (same format as get_screen) after the action settles.", true)

    private val readOnly = buildJsonObject { put("readOnlyHint", true); put("openWorldHint", false) }
    private val action = buildJsonObject { put("readOnlyHint", false); put("destructiveHint", false); put("openWorldHint", false) }

    private const val ID_DESC = "Element number from the latest get_screen output."
    private const val PX = "Real screen pixels."

    val all: List<ToolDefinition> = listOf(
        ToolDefinition(
            "get_screen",
            "Get the foreground app package and its UI as numbered elements, e.g. `[7] Button \"Send\"`. " +
                "Call this first and use tap(id) with the number shown. Ids change on every call. " +
                "States in parentheses: focused, checked/unchecked, selected, disabled, scrollable, password, clickable.",
            schema { bool("include_bounds", "Append each element's bounds [left,top][right,bottom] in screen pixels.", false) },
            title = "Get screen", annotations = readOnly,
        ),
        ToolDefinition(
            "screenshot",
            "Capture the screen as a JPEG image. Use only when get_screen lacks the information (games, video, canvas, images). " +
                "The image is downscaled; multiply image coordinates by the returned scale to get screen pixels for tap(x,y). " +
                "Fails on secure screens (FLAG_SECURE, e.g. banking apps).",
            schema { int("max_width", "Maximum image width in pixels.", min = 120, max = 1440, default = 720) },
            title = "Screenshot", annotations = readOnly,
        ),
        ToolDefinition(
            "tap",
            "Tap an element by id (preferred) or a point by x,y. With id, clicks the element (or its nearest clickable ancestor) " +
                "and falls back to a gesture at its center. Use x,y only when the element is not in the tree. $PX",
            schema {
                int("id", ID_DESC, min = 1)
                int("x", "X coordinate. $PX", min = 0)
                int("y", "Y coordinate. $PX", min = 0)
                returnScreen()
            },
            title = "Tap", annotations = action,
        ),
        ToolDefinition(
            "long_press",
            "Long-press an element by id or a point by x,y (e.g. to open context menus or select text). $PX",
            schema {
                int("id", ID_DESC, min = 1)
                int("x", "X coordinate. $PX", min = 0)
                int("y", "Y coordinate. $PX", min = 0)
                int("duration_ms", "Press duration.", min = 300, max = 5000, default = 800)
                returnScreen()
            },
            title = "Long press", annotations = action,
        ),
        ToolDefinition(
            "type_text",
            "Type text into an input field (any language, including Korean). Without id, uses the focused field; tap the field first if none is focused. " +
                "clear=true replaces the current content; clear=false appends. submit=true presses the keyboard's enter/search action afterwards.",
            schema(required = listOf("text")) {
                str("text", "Text to enter.")
                int("id", "Input element number from get_screen. Omit to use the focused field.", min = 1)
                bool("clear", "Replace the existing text instead of appending.", true)
                bool("submit", "Press enter / IME action (search, send, go) after typing.", false)
                returnScreen()
            },
            title = "Type text", annotations = action,
        ),
        ToolDefinition(
            "swipe",
            "Swipe from (x1,y1) to (x2,y2). For scrolling lists prefer scroll. $PX",
            schema(required = listOf("x1", "y1", "x2", "y2")) {
                int("x1", "Start X. $PX", min = 0)
                int("y1", "Start Y. $PX", min = 0)
                int("x2", "End X. $PX", min = 0)
                int("y2", "End Y. $PX", min = 0)
                int("duration_ms", "Swipe duration.", min = 50, max = 5000, default = 300)
                returnScreen()
            },
            title = "Swipe", annotations = action,
        ),
        ToolDefinition(
            "scroll",
            "Scroll content in a direction: 'down' reveals content further down (like swiping up). " +
                "Without id, scrolls the largest scrollable element, or swipes the screen center if there is none.",
            schema(required = listOf("direction")) {
                str("direction", "Direction to move the content view.", listOf("up", "down", "left", "right"))
                int("id", "Scrollable element number from get_screen.", min = 1)
                returnScreen()
            },
            title = "Scroll", annotations = action,
        ),
        ToolDefinition(
            "press_key",
            "Press a system key: back, home, recents (app switcher), notifications (pull down shade), quick_settings.",
            schema(required = listOf("key")) {
                str("key", "Key to press.", listOf("back", "home", "recents", "notifications", "quick_settings"))
                returnScreen()
            },
            title = "Press key", annotations = action,
        ),
        ToolDefinition(
            "open_app",
            "Launch an app by name (any language, case-insensitive, partial match OK, e.g. '카카오톡', 'youtube') or package name. " +
                "If several apps match, returns the candidates; call again with the exact name or package.",
            schema(required = listOf("name_or_package")) {
                str("name_or_package", "App label or package name.")
                returnScreen()
            },
            title = "Open app", annotations = action,
        ),
        ToolDefinition(
            "list_apps",
            "List launchable apps as 'label — package'. Optionally filter by a substring of the label or package.",
            schema { str("query", "Optional filter.") },
            title = "List apps", annotations = readOnly,
        ),
        ToolDefinition(
            "wait",
            "Wait for a number of milliseconds (max $MAX_WAIT_MS), e.g. for loading. Does not return the screen.",
            schema(required = listOf("ms")) { int("ms", "Milliseconds to wait.", min = 0, max = MAX_WAIT_MS) },
            title = "Wait", annotations = readOnly,
        ),
        ToolDefinition(
            "device_info",
            "Battery level and charging, screen on/locked state, resolution and density, Android version and model.",
            schema { },
            title = "Device info", annotations = readOnly,
        ),
        ToolDefinition(
            "lock_screen",
            "Turn the screen off and lock the phone, e.g. when the task is finished. " +
                "Screen tools turn it back on automatically (only with a swipe lock or no lock).",
            schema { },
            title = "Lock screen", annotations = action,
        ),
        ToolDefinition(
            "keep_screen_on",
            "Keep the screen on (no timeout) until called with on=false or lock_screen. on=true also turns the screen on.",
            schema { bool("on", "true: turn on and keep on. false: let the screen time out normally again.", true) },
            title = "Keep screen on", annotations = action,
        ),
    )
}
