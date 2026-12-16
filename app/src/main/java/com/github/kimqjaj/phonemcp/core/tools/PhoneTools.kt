package com.github.kimqjaj.phonemcp.core.tools

import com.github.kimqjaj.phonemcp.core.apps.AppMatcher
import com.github.kimqjaj.phonemcp.core.apps.MatchResult
import com.github.kimqjaj.phonemcp.core.mcp.ToolContent
import com.github.kimqjaj.phonemcp.core.mcp.ToolDefinition
import com.github.kimqjaj.phonemcp.core.mcp.ToolException
import com.github.kimqjaj.phonemcp.core.mcp.ToolProvider
import com.github.kimqjaj.phonemcp.core.mcp.ToolResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.util.Locale

/**
 * Maps MCP tool calls onto a [DeviceController]. Calls are serialized: the phone has one screen.
 * [callTimeoutMs] limits the time a call runs once it holds the lock; time spent waiting for
 * an earlier call to finish does not count.
 */
class PhoneTools(
    private val device: DeviceController,
    private val callTimeoutMs: Long = 30_000,
    private val settleMs: Long = 500,
    private val minScreenshotIntervalMs: Long = 1_000,
    private val clock: () -> Long = System::currentTimeMillis,
) : ToolProvider {

    private val mutex = Mutex()
    private var lastScreenshotAt = Long.MIN_VALUE / 2

    override fun listTools(): List<ToolDefinition> = ToolSchemas.all

    override suspend fun callTool(name: String, arguments: JsonObject): ToolResult = mutex.withLock {
        withTimeoutOrNull(callTimeoutMs) {
            val a = Args(arguments)
            val note = if (name in NEEDS_SCREEN) device.ensureScreenOn() else null
            val result = run(name, a)
            if (note == null) result else result.withNote(note)
        } ?: throw ToolException("Tool '$name' timed out after ${callTimeoutMs}ms")
    }

    private fun ToolResult.withNote(note: String): ToolResult {
        val i = content.indexOfFirst { it is ToolContent.Text }
        val line = "[$note]"
        if (i < 0) return copy(content = listOf(ToolContent.Text(line)) + content)
        val t = content[i] as ToolContent.Text
        return copy(content = content.toMutableList().also { it[i] = ToolContent.Text(line + "\n" + t.text) })
    }

    private suspend fun run(name: String, a: Args): ToolResult {
        return when (name) {
            "get_screen" -> ToolResult.text(device.getScreen(a.bool("include_bounds", false)))
            "screenshot" -> screenshot(a)
            "tap" -> action(a) { device.tap(a.target()) }
            "long_press" -> {
                val target = a.target()
                val duration = a.int("duration_ms", 800, 300, 5000).toLong()
                action(a) { device.longPress(target, duration) }
            }
            "type_text" -> {
                val text = a.requireString("text", allowEmpty = true)
                val id = a.intOrNull("id", min = 1)
                val clear = a.bool("clear", true)
                val submit = a.bool("submit", false)
                action(a) { device.typeText(text, id, clear, submit) }
            }
            "swipe" -> {
                val x1 = a.requireInt("x1", 0); val y1 = a.requireInt("y1", 0)
                val x2 = a.requireInt("x2", 0); val y2 = a.requireInt("y2", 0)
                val d = a.int("duration_ms", 300, 50, 5000).toLong()
                action(a) { device.swipe(x1, y1, x2, y2, d) }
            }
            "scroll" -> {
                val dir = a.enum("direction", DIRECTIONS)
                val id = a.intOrNull("id", min = 1)
                action(a) { device.scroll(dir, id) }
            }
            "press_key" -> {
                val key = a.enum("key", KEYS)
                action(a) { device.pressKey(key) }
            }
            "open_app" -> openApp(a)
            "list_apps" -> listApps(a)
            "wait" -> {
                val ms = a.requireInt("ms", 0, ToolSchemas.MAX_WAIT_MS)
                delay(ms.toLong())
                ToolResult.text("Waited ${ms}ms")
            }
            "device_info" -> ToolResult.text(device.deviceInfo())
            "lock_screen" -> ToolResult.text(device.lockScreen())
            "keep_screen_on" -> {
                val on = a.bool("on", true)
                val note = if (on) device.ensureScreenOn() else null
                val result = ToolResult.text(device.keepScreenOn(on))
                if (note == null) result else result.withNote(note)
            }
            else -> throw ToolException("Unknown tool: $name")
        }
    }

    private suspend fun action(a: Args, block: suspend () -> String): ToolResult {
        val returnScreen = a.bool("return_screen", true)
        val message = block()
        if (!returnScreen) return ToolResult.text(message)
        device.waitForIdle(settleMs)
        val screen = runCatching { device.getScreen(false) }
            .getOrElse { "(could not read screen: ${it.message})" }
        return ToolResult.text("$message\n\n$screen")
    }

    private suspend fun screenshot(a: Args): ToolResult {
        val maxWidth = a.int("max_width", 720, 120, 1440)
        val wait = lastScreenshotAt + minScreenshotIntervalMs - clock()
        if (wait > 0) delay(wait)
        lastScreenshotAt = clock()
        val shot = device.screenshot(maxWidth, JPEG_QUALITY)
        val info = String.format(
            Locale.ROOT,
            "Screenshot %dx%d (screen %dx%d). scale=%.4f: screen_x = image_x * %.4f, screen_y = image_y * %.4f",
            shot.width, shot.height, shot.screenWidth, shot.screenHeight, shot.scale, shot.scale, shot.scale,
        )
        return ToolResult(listOf(ToolContent.Image(shot.jpegBase64, "image/jpeg"), ToolContent.Text(info)))
    }

    private suspend fun openApp(a: Args): ToolResult {
        val query = a.requireString("name_or_package")
        return when (val m = AppMatcher.match(query, device.listApps())) {
            is MatchResult.Found -> action(a) { device.launchApp(m.app.packageName) }
            is MatchResult.Ambiguous -> ToolResult.error(
                "Several apps match '$query'. Call open_app again with one of:\n" +
                    m.candidates.joinToString("\n") { "${it.label} — ${it.packageName}" },
            )
            MatchResult.NotFound -> ToolResult.error("No launchable app matches '$query'. Use list_apps to see installed apps.")
        }
    }

    private suspend fun listApps(a: Args): ToolResult {
        val apps = AppMatcher.filter(a.stringOrNull("query"), device.listApps())
        if (apps.isEmpty()) return ToolResult.text("No apps found.")
        return ToolResult.text("${apps.size} apps:\n" + apps.joinToString("\n") { "${it.label} — ${it.packageName}" })
    }

    companion object {
        /** Tools that read or touch the screen and therefore need it on and unlocked. */
        private val NEEDS_SCREEN = setOf(
            "get_screen", "screenshot", "tap", "long_press", "type_text", "swipe", "scroll", "press_key", "open_app",
        )

        const val JPEG_QUALITY = 70
        val DIRECTIONS = mapOf(
            "up" to ScrollDirection.UP, "down" to ScrollDirection.DOWN,
            "left" to ScrollDirection.LEFT, "right" to ScrollDirection.RIGHT,
        )
        val KEYS = mapOf(
            "back" to Key.BACK, "home" to Key.HOME, "recents" to Key.RECENTS,
            "notifications" to Key.NOTIFICATIONS, "quick_settings" to Key.QUICK_SETTINGS,
        )
    }
}
