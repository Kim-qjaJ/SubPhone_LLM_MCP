package com.github.kimqjaj.phonemcp.accessibility

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle

/**
 * Invisible activity that turns the screen on and asks the system to dismiss a non-secure
 * (swipe / none) lock screen, then finishes so the previous app is shown again.
 * Started by [AndroidDeviceController.ensureScreenOn] from the accessibility service.
 */
class WakeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val km = getSystemService(KeyguardManager::class.java)
        if (km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = done()
                override fun onDismissCancelled() = done()
                override fun onDismissError() = done()
            })
            // Never linger if the callback does not arrive.
            window.decorView.postDelayed({ done() }, MAX_SHOW_MS)
        } else {
            done()
        }
    }

    private fun done() {
        if (!isFinishing) finish()
    }

    private companion object {
        const val MAX_SHOW_MS = 3_000L
    }
}
