package com.github.kimqjaj.phonemcp.core.tools

import com.github.kimqjaj.phonemcp.core.apps.AppInfo

enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

enum class Key { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS }

class Screenshot(
    val jpegBase64: String,
    val width: Int,
    val height: Int,
    val screenWidth: Int,
    val screenHeight: Int,
) {
    /** Multiply image coordinates by this to get real screen pixels. */
    val scale: Double get() = screenWidth.toDouble() / width
}

/**
 * Everything the tools need from the phone. The Android implementation talks to the
 * accessibility service; tests use a fake. Methods throw
 * [com.github.kimqjaj.phonemcp.core.mcp.ToolException] for user-facing errors
 * (service off, stale id, secure screen...). Action methods return a one-line description.
 */
interface DeviceController {
    /** Takes a fresh snapshot (renumbering elements) and returns its text. */
    suspend fun getScreen(includeBounds: Boolean = false): String

    suspend fun screenshot(maxWidth: Int, quality: Int): Screenshot

    suspend fun tap(target: Target): String
    suspend fun longPress(target: Target, durationMs: Long): String
    suspend fun typeText(text: String, id: Int?, clear: Boolean, submit: Boolean): String
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): String
    suspend fun scroll(direction: ScrollDirection, id: Int?): String
    suspend fun pressKey(key: Key): String

    suspend fun listApps(): List<AppInfo>
    suspend fun launchApp(packageName: String): String

    suspend fun deviceInfo(): String

    /** Turns the screen off and locks the phone. Returns a short confirmation. */
    suspend fun lockScreen(): String

    /** Holds the screen on (no timeout) while [on]; lockScreen also releases it. Returns a short confirmation. */
    suspend fun keepScreenOn(on: Boolean): String

    /**
     * Turns the screen on and dismisses a swipe (non-secure) lock screen if needed, so the
     * screen can be read and touched. Returns a short note when it had to wake the phone,
     * null when the screen was already usable. Throws ToolException if a PIN/pattern lock remains.
     */
    suspend fun ensureScreenOn(): String?

    /** Waits until accessibility events stop for a short quiet period, at most [maxMs]. */
    suspend fun waitForIdle(maxMs: Long)
}
