package com.github.kimqjaj.phonemcp.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Thin service: it only exposes itself through [AccessibilityBridge] and records event times
 * for "wait until the screen settles". All logic lives in [AndroidDeviceController].
 */
class PhoneAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityBridge.attach(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = android.os.SystemClock.uptimeMillis()
        AccessibilityBridge.lastEventAt.set(now)
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            AccessibilityBridge.lastWindowChangeAt.set(now)
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        AccessibilityBridge.detach(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AccessibilityBridge.detach(this)
        super.onDestroy()
    }
}

/** Singleton holder for the running service instance. */
object AccessibilityBridge {
    @Volatile
    var service: PhoneAccessibilityService? = null
        private set

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    /** uptimeMillis of the last accessibility event. */
    val lastEventAt = AtomicLong(0)

    /** uptimeMillis of the last window state / windows change (screen transition). */
    val lastWindowChangeAt = AtomicLong(0)

    internal fun attach(s: PhoneAccessibilityService) {
        service = s
        _connected.value = true
    }

    internal fun detach(s: PhoneAccessibilityService) {
        if (service === s) {
            service = null
            _connected.value = false
        }
    }
}
