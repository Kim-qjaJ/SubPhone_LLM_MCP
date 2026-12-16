package com.github.kimqjaj.phonemcp.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import com.github.kimqjaj.phonemcp.core.apps.AppInfo
import com.github.kimqjaj.phonemcp.core.mcp.ToolException
import com.github.kimqjaj.phonemcp.core.tools.DeviceController
import com.github.kimqjaj.phonemcp.core.tools.Key
import com.github.kimqjaj.phonemcp.core.tools.ScrollDirection
import com.github.kimqjaj.phonemcp.core.tools.Screenshot
import com.github.kimqjaj.phonemcp.core.tools.Target
import com.github.kimqjaj.phonemcp.core.tree.Rect
import com.github.kimqjaj.phonemcp.core.tree.Snapshot
import com.github.kimqjaj.phonemcp.core.tree.SnapshotEntry
import com.github.kimqjaj.phonemcp.core.tree.SnapshotRegistry
import com.github.kimqjaj.phonemcp.core.tree.TreeSerializer
import com.github.kimqjaj.phonemcp.core.tree.WindowRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.resume

class AndroidDeviceController(
    context: Context,
    private val registry: SnapshotRegistry = SnapshotRegistry(),
    private val serializer: TreeSerializer = TreeSerializer(),
) : DeviceController {

    private val app = context.applicationContext

    // ---------------------------------------------------------------- helpers

    private fun service(): PhoneAccessibilityService = AccessibilityBridge.service ?: throw ToolException(
        "Accessibility service is off. On the phone, open the Phone MCP app and turn on its accessibility service " +
            "(Settings > Accessibility > Installed apps > Phone MCP). If the switch is greyed out, first allow restricted settings " +
            "(Settings > Apps > Phone MCP > ⋮ > Allow restricted settings).",
    )

    private fun screenSize(ctx: Context): Pair<Int, Int> {
        val b = ctx.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        return b.width() to b.height()
    }

    /** Like [takeSnapshot], but tolerates the brief moment during app switches when no window is active. */
    private suspend fun takeSnapshotRetrying(s: AccessibilityService, includeBounds: Boolean): Snapshot {
        val deadline = SystemClock.uptimeMillis() + NO_WINDOW_RETRY_MS
        while (true) {
            try {
                return takeSnapshot(s, includeBounds)
            } catch (e: ToolException) {
                if (SystemClock.uptimeMillis() >= deadline) throw e
                delay(100)
            }
        }
    }

    private fun activePackage(s: AccessibilityService): String? =
        runCatching { s.rootInActiveWindow?.packageName?.toString() }.getOrNull()

    private fun takeSnapshot(s: AccessibilityService, includeBounds: Boolean): Snapshot {
        val windows = runCatching { s.windows }.getOrDefault(emptyList())
        val imeVisible = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val picked = windows
            .filter { w ->
                when (w.type) {
                    AccessibilityWindowInfo.TYPE_APPLICATION -> true
                    AccessibilityWindowInfo.TYPE_SYSTEM -> w.isActive || w.isFocused
                    else -> false
                }
            }
            .sortedByDescending { it.isActive }
        var roots = picked.mapNotNull { w ->
            w.root?.let { WindowRoot(it.packageName?.toString(), AccessibilityUiNode(it), w.title?.toString()) }
        }
        if (roots.isEmpty()) {
            s.rootInActiveWindow?.let { roots = listOf(WindowRoot(it.packageName?.toString(), AccessibilityUiNode(it))) }
        }
        if (roots.isEmpty()) {
            throw ToolException("Could not read the screen (no active window). The screen may be off or locked; check device_info, or try screenshot.")
        }
        return serializer.serialize(roots, registry.nextSequence(), imeVisible, includeBounds)
    }

    private fun screenWarnings(): String {
        val pm = app.getSystemService(PowerManager::class.java)
        val km = app.getSystemService(KeyguardManager::class.java)
        return buildString {
            if (!pm.isInteractive) append("[warning: screen is off — gestures will not work until it is on]\n")
            else if (km.isKeyguardLocked) append("[warning: lock screen is showing]\n")
        }
    }

    /** Resolves an id from the latest snapshot and checks the node still exists. */
    private fun resolve(id: Int): Pair<SnapshotEntry, AccessibilityNodeInfo> {
        val entry = registry.resolve(id)
        val info = (entry.node as? AccessibilityUiNode)?.info ?: throw SnapshotRegistry.staleError(id)
        if (!info.refresh()) throw SnapshotRegistry.staleError(id)
        return entry to info
    }

    private fun describe(e: SnapshotEntry) =
        "[${e.id}] ${e.type}" + if (e.label.isNotEmpty()) " \"${e.label.take(40)}\"" else ""

    private fun clampPoint(s: Context, x: Int, y: Int): Pair<Float, Float> {
        val (w, h) = screenSize(s)
        return x.coerceIn(0, w - 1).toFloat() to y.coerceIn(0, h - 1).toFloat()
    }

    private fun checkPoint(s: Context, x: Int, y: Int) {
        val (w, h) = screenSize(s)
        if (x >= w || y >= h) throw ToolException("Point ($x,$y) is outside the screen (${w}x$h pixels).")
    }

    private suspend fun gesture(s: AccessibilityService, path: Path, durationMs: Long): Boolean =
        withContext(Dispatchers.Main) {
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(1)))
                .build()
            withTimeoutOrNull(durationMs + 5_000) {
                suspendCancellableCoroutine { cont ->
                    val accepted = s.dispatchGesture(
                        g,
                        object : AccessibilityService.GestureResultCallback() {
                            override fun onCompleted(d: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                            override fun onCancelled(d: GestureDescription?) { if (cont.isActive) cont.resume(false) }
                        },
                        null,
                    )
                    if (!accepted && cont.isActive) cont.resume(false)
                }
            } ?: false
        }

    private suspend fun tapAt(s: AccessibilityService, x: Float, y: Float, durationMs: Long = 50): Boolean =
        gesture(s, Path().apply { moveTo(x, y) }, durationMs)

    private fun clickableAncestor(info: AccessibilityNodeInfo, longClick: Boolean): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = info
        var depth = 0
        while (n != null && depth < 8) {
            if (if (longClick) n.isLongClickable else n.isClickable) return n
            n = n.parent
            depth++
        }
        return null
    }

    // ---------------------------------------------------------------- DeviceController

    override suspend fun getScreen(includeBounds: Boolean): String = withContext(Dispatchers.Default) {
        val s = service()
        val snap = takeSnapshotRetrying(s, includeBounds)
        registry.publish(snap)
        screenWarnings() + snap.text + browserHint(snap.packageName)
    }

    /** Samsung Internet does not expose web page content to accessibility services (Chrome does). */
    private fun browserHint(pkg: String?): String =
        if (pkg != null && pkg.startsWith("com.sec.android.app.sbrowser")) {
            "\n[note: Samsung Internet hides web page content from accessibility, so only the browser toolbar is listed. " +
                "Use screenshot and tap(x,y) for the page, or open the URL in Chrome (open_app 'chrome'), whose page content is fully listed.]"
        } else ""

    override suspend fun screenshot(maxWidth: Int, quality: Int): Screenshot {
        val s = service()
        val full = captureBitmap(s) ?: run {
            delay(400) // system rate limit between screenshots
            captureBitmap(s)
        } ?: throw ToolException("Screenshot failed: the system rejected the request. Try again in a moment.")
        return withContext(Dispatchers.Default) {
            try {
                val scaled = if (full.width > maxWidth) {
                    Bitmap.createScaledBitmap(full, maxWidth, (full.height.toLong() * maxWidth / full.width).toInt().coerceAtLeast(1), true)
                } else full
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                val result = Screenshot(
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP),
                    scaled.width, scaled.height, full.width, full.height,
                )
                if (scaled !== full) scaled.recycle()
                result
            } finally {
                full.recycle()
            }
        }
    }

    /** null = retryable (interval too short); throws for permanent failures. */
    private suspend fun captureBitmap(s: AccessibilityService): Bitmap? = (withTimeoutOrNull(5_000) {
        suspendCancellableCoroutine<Result<Bitmap?>> { cont ->
            s.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                s.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                        val hb = r.hardwareBuffer
                        val bmp = try {
                            Bitmap.wrapHardwareBuffer(hb, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                        } finally {
                            hb.close()
                        }
                        if (cont.isActive) {
                            cont.resume(
                                if (bmp != null) Result.success(bmp)
                                else Result.failure(ToolException("Screenshot failed: could not decode the image.")),
                            )
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        if (!cont.isActive) return
                        cont.resume(
                            if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) Result.success(null)
                            else Result.failure(ToolException(screenshotError(errorCode))),
                        )
                    }
                },
            )
        }
    } ?: throw ToolException("Screenshot timed out.")).getOrThrow()

    private fun screenshotError(code: Int) = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
            "Screenshot blocked: the screen shows secure content (FLAG_SECURE, e.g. banking, DRM or password screens). Use get_screen instead."
        AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
            "Screenshot failed: the accessibility service lacks screenshot permission. Turn the service off and on again."
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "Screenshot failed: invalid display."
        else -> "Screenshot failed (error code $code). The screen may be off or showing secure content."
    }

    override suspend fun tap(target: Target): String = withContext(Dispatchers.Default) {
        val s = service()
        when (target) {
            is Target.Point -> {
                checkPoint(s, target.x, target.y)
                val (x, y) = clampPoint(s, target.x, target.y)
                if (!tapAt(s, x, y)) throw ToolException("Tap gesture at (${target.x},${target.y}) was cancelled.")
                "Tapped (${target.x},${target.y})"
            }
            is Target.Node -> {
                val (entry, info) = resolve(target.id)
                val clickable = clickableAncestor(info, longClick = false)
                if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    "Tapped ${describe(entry)}"
                } else {
                    val b = info.screenBounds()
                    if (b.isEmpty) throw ToolException("Element [${target.id}] has no on-screen area. Scroll it into view, then call get_screen.")
                    val (x, y) = clampPoint(s, b.centerX, b.centerY)
                    if (!tapAt(s, x, y)) throw ToolException("Tap gesture on [${target.id}] was cancelled.")
                    "Tapped ${describe(entry)} at (${b.centerX},${b.centerY}) by gesture"
                }
            }
        }
    }

    override suspend fun longPress(target: Target, durationMs: Long): String = withContext(Dispatchers.Default) {
        val s = service()
        val (x, y, what) = when (target) {
            is Target.Point -> {
                checkPoint(s, target.x, target.y)
                Triple(target.x, target.y, "(${target.x},${target.y})")
            }
            is Target.Node -> {
                val (entry, info) = resolve(target.id)
                // Prefer the semantic action only when the default duration was requested.
                val lc = clickableAncestor(info, longClick = true)
                if (durationMs == 800L && lc != null && lc.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                    return@withContext "Long-pressed ${describe(entry)}"
                }
                val b = info.screenBounds()
                if (b.isEmpty) throw ToolException("Element [${target.id}] has no on-screen area.")
                Triple(b.centerX, b.centerY, describe(entry))
            }
        }
        val (fx, fy) = clampPoint(s, x, y)
        if (!tapAt(s, fx, fy, durationMs)) throw ToolException("Long-press gesture was cancelled.")
        "Long-pressed $what for ${durationMs}ms"
    }

    override suspend fun typeText(text: String, id: Int?, clear: Boolean, submit: Boolean): String = withContext(Dispatchers.Default) {
        val s = service()
        val (label, field) = if (id != null) {
            val (entry, info) = resolve(id)
            val editable = if (info.isEditable) info else findEditable(info)
                ?: throw ToolException("Element [$id] is not a text field. Use the id of an EditText from get_screen.")
            editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            describe(entry) to editable
        } else {
            val focused = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: throw ToolException("No text field is focused. Tap an input field first, or pass its id.")
            if (!focused.isEditable) {
                throw ToolException("The focused element is not a text field. Tap an input field first, or pass its id.")
            }
            "the focused field" to focused
        }

        val existing = if (clear || field.isShowingHintText) "" else field.text?.toString().orEmpty()
        val newText = existing + text
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        var ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        var how = ""
        if (!ok && text.isNotEmpty()) {
            // Fallback for fields that ignore SET_TEXT: paste through the clipboard.
            if (clear) {
                field.performAction(
                    AccessibilityNodeInfo.ACTION_SET_SELECTION,
                    Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, field.text?.length ?: 0)
                    },
                )
            }
            withContext(Dispatchers.Main) {
                app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("phone-mcp", text))
            }
            ok = field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            how = " via paste"
        }
        if (!ok) throw ToolException("Could not enter text into $label: the field does not accept accessibility input. Try tapping it first.")

        var msg = "Typed ${text.length} chars into $label$how"
        if (submit) {
            field.refresh()
            val submitted = field.performAction(AccessibilityAction.ACTION_IME_ENTER.id)
            msg += if (submitted) " and pressed enter" else ". Enter/submit failed: tap the send or search button instead"
        }
        msg
    }

    private fun findEditable(n: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 6) return null
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            if (c.isEditable) return c
            findEditable(c, depth + 1)?.let { return it }
        }
        return null
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): String = withContext(Dispatchers.Default) {
        val s = service()
        checkPoint(s, x1, y1)
        checkPoint(s, x2, y2)
        val (ax, ay) = clampPoint(s, x1, y1)
        val (bx, by) = clampPoint(s, x2, y2)
        val ok = gesture(s, Path().apply { moveTo(ax, ay); lineTo(bx, by) }, durationMs)
        if (!ok) throw ToolException("Swipe gesture was cancelled.")
        "Swiped ($x1,$y1) → ($x2,$y2) in ${durationMs}ms"
    }

    override suspend fun scroll(direction: ScrollDirection, id: Int?): String = withContext(Dispatchers.Default) {
        val s = service()
        val dirName = direction.name.lowercase(Locale.ROOT)
        val (info, label) = if (id != null) {
            val (entry, info) = resolve(id)
            info to describe(entry)
        } else {
            val node = (takeSnapshot(s, false).largestScrollable as? AccessibilityUiNode)?.info
            node to "the main list"
        }

        if (info != null) {
            val directional = when (direction) {
                ScrollDirection.UP -> AccessibilityAction.ACTION_SCROLL_UP
                ScrollDirection.DOWN -> AccessibilityAction.ACTION_SCROLL_DOWN
                ScrollDirection.LEFT -> AccessibilityAction.ACTION_SCROLL_LEFT
                ScrollDirection.RIGHT -> AccessibilityAction.ACTION_SCROLL_RIGHT
            }
            val generic = if (direction == ScrollDirection.DOWN || direction == ScrollDirection.RIGHT) {
                AccessibilityAction.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityAction.ACTION_SCROLL_BACKWARD
            }
            val actions = info.actionList.map { it.id }.toSet()
            for (a in listOf(directional, generic)) {
                if (a.id in actions && info.performAction(a.id)) return@withContext "Scrolled $dirName in $label"
            }
            val b = info.screenBounds()
            if (!b.isEmpty && swipeIn(s, b, direction)) return@withContext "Scrolled $dirName in $label by swipe"
            if (id != null) throw ToolException("Could not scroll [$id] $dirName (it may already be at the end).")
        }
        val (w, h) = screenSize(s)
        if (!swipeIn(s, Rect(0, 0, w, h), direction)) throw ToolException("Scroll gesture was cancelled.")
        "No scrollable element found; swiped the screen center to scroll $dirName"
    }

    /** Swipe inside [b] so the content moves to reveal [direction]. */
    private suspend fun swipeIn(s: AccessibilityService, b: Rect, direction: ScrollDirection): Boolean {
        val cx = b.centerX.toFloat(); val cy = b.centerY.toFloat()
        val near = 0.25f; val far = 0.75f
        val path = Path()
        when (direction) {
            ScrollDirection.DOWN -> { path.moveTo(cx, b.top + b.height * far); path.lineTo(cx, b.top + b.height * near) }
            ScrollDirection.UP -> { path.moveTo(cx, b.top + b.height * near); path.lineTo(cx, b.top + b.height * far) }
            ScrollDirection.RIGHT -> { path.moveTo(b.left + b.width * far, cy); path.lineTo(b.left + b.width * near, cy) }
            ScrollDirection.LEFT -> { path.moveTo(b.left + b.width * near, cy); path.lineTo(b.left + b.width * far, cy) }
        }
        return gesture(s, path, 300)
    }

    override suspend fun pressKey(key: Key): String {
        val s = service()
        val action = when (key) {
            Key.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            Key.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            Key.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
            Key.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            Key.QUICK_SETTINGS -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
        }
        if (!s.performGlobalAction(action)) throw ToolException("The system refused the ${key.name.lowercase()} action.")
        return "Pressed ${key.name.lowercase()}"
    }

    /** Invisible 1x1 overlay whose FLAG_KEEP_SCREEN_ON stops the screen timeout; null when not held. */
    private var keepOnView: View? = null

    override suspend fun keepScreenOn(on: Boolean): String = withContext(Dispatchers.Main) {
        val s = service()
        val wm = s.getSystemService(WindowManager::class.java)
        if (on) {
            if (keepOnView?.isAttachedToWindow != true) {
                val view = View(s)
                val params = WindowManager.LayoutParams(
                    1, 1,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSPARENT,
                ).apply { gravity = Gravity.TOP or Gravity.START }
                try {
                    wm.addView(view, params)
                } catch (e: RuntimeException) {
                    throw ToolException("Could not keep the screen on: ${e.message}")
                }
                keepOnView = view
            }
            "Screen will stay on until keep_screen_on(on=false) or lock_screen."
        } else {
            releaseKeepOn(wm)
            "Screen timeout is back to normal."
        }
    }

    private fun releaseKeepOn(wm: WindowManager) {
        val view = keepOnView ?: return
        keepOnView = null
        try { wm.removeView(view) } catch (_: RuntimeException) { /* already gone with the service */ }
    }

    override suspend fun lockScreen(): String {
        withContext(Dispatchers.Main) { releaseKeepOn(service().getSystemService(WindowManager::class.java)) }
        if (!service().performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)) {
            throw ToolException("The system refused to lock the screen.")
        }
        return "Screen turned off and locked."
    }

    override suspend fun listApps(): List<AppInfo> = withContext(Dispatchers.IO) {
        val pm = app.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .map { AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.packageName }
    }

    override suspend fun ensureScreenOn(): String? {
        val pm = app.getSystemService(PowerManager::class.java)
        val km = app.getSystemService(KeyguardManager::class.java)
        if (pm.isInteractive && !km.isKeyguardLocked) return null
        val s = service()
        val wasOff = !pm.isInteractive
        // An accessibility service may start activities from the background.
        s.startActivity(
            Intent(s, WakeActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
            ),
        )
        val deadline = SystemClock.uptimeMillis() + WAKE_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline && !(pm.isInteractive && !km.isKeyguardLocked)) delay(100)
        if (!pm.isInteractive) throw ToolException("Could not turn the screen on.")
        if (km.isKeyguardLocked) {
            throw ToolException(
                if (km.isDeviceSecure) "The phone is locked with a PIN, pattern or password, which cannot be unlocked automatically. " +
                    "Ask the user to unlock it, or to set the lock type to Swipe or None."
                else "The screen is on but the lock screen could not be dismissed. Try swipe(540, 1900, 540, 600) or ask the user.",
            )
        }
        // Let the invisible wake activity finish and the previous app come back.
        val back = SystemClock.uptimeMillis() + 1_000
        while (SystemClock.uptimeMillis() < back && activePackage(s) == app.packageName) delay(50)
        waitForIdle(1_500)
        return if (wasOff) "screen was off — turned it on and dismissed the lock screen" else "lock screen was showing — dismissed it"
    }

    override suspend fun launchApp(packageName: String): String {
        val s = service() // launching from the bound accessibility service is allowed from the background
        val intent = s.packageManager.getLaunchIntentForPackage(packageName)
            ?: throw ToolException("App $packageName has no launcher activity.")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        withContext(Dispatchers.Main) { s.startActivity(intent) }
        // Wait until the app is actually in front, so the returned screen is the app, not the previous one.
        val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (activePackage(s) == packageName) return "Launched $packageName"
            delay(100)
        }
        return "Launched $packageName (it is still opening; call get_screen if the screen below is not the app yet)"
    }

    override suspend fun deviceInfo(): String {
        val bm = app.getSystemService(BatteryManager::class.java)
        val pm = app.getSystemService(PowerManager::class.java)
        val km = app.getSystemService(KeyguardManager::class.java)
        val dm = app.resources.displayMetrics
        // WindowManager needs a visual context; without the service fall back to display metrics.
        val (w, h) = AccessibilityBridge.service?.let { screenSize(it) } ?: (dm.widthPixels to dm.heightPixels)
        return buildString {
            appendLine("model: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("battery: ${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%, charging=${bm.isCharging}")
            appendLine("screen_on: ${pm.isInteractive}, locked: ${km.isKeyguardLocked}, secure_lock: ${km.isDeviceSecure}")
            appendLine("resolution: ${w}x$h px, density: ${dm.densityDpi} dpi (scale ${dm.density})")
            append("accessibility_service: ${if (AccessibilityBridge.service != null) "on" else "off"}")
        }
    }

    /**
     * Waits for the screen to settle: at least 100 ms, then until accessibility events have been quiet
     * for 200 ms. If a window transition started (window state change), allows up to
     * [TRANSITION_WAIT_MS] instead of [maxMs], because new screens take longer than in-place updates.
     */
    override suspend fun waitForIdle(maxMs: Long) {
        val start = SystemClock.uptimeMillis()
        val quietMs = 200L
        delay(minOf(100L, maxMs))
        while (true) {
            val now = SystemClock.uptimeMillis()
            val transitioning = AccessibilityBridge.lastWindowChangeAt.get() >= start
            val limit = if (transitioning) maxOf(maxMs, TRANSITION_WAIT_MS) else maxMs
            if (now - start >= limit) return
            if (now - AccessibilityBridge.lastEventAt.get() >= quietMs) return
            delay(30)
        }
    }

    private companion object {
        const val WAKE_TIMEOUT_MS = 4_000L
        const val NO_WINDOW_RETRY_MS = 1_500L
        const val LAUNCH_WAIT_MS = 3_000L
        const val TRANSITION_WAIT_MS = 2_000L
    }
}
