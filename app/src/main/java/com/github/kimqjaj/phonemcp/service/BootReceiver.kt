package com.github.kimqjaj.phonemcp.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.github.kimqjaj.phonemcp.graph

/**
 * Starts the server after boot when "auto start" is on, and after an app update when the
 * server was running. specialUse foreground services may be started from BOOT_COMPLETED
 * (Android 15 only restricts camera, dataSync, mediaPlayback, mediaProjection, phoneCall, microphone).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val settings = context.graph.settings
        val start = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> settings.autoStart.value
            Intent.ACTION_MY_PACKAGE_REPLACED -> settings.serverWanted
            else -> false
        }
        if (start) {
            try {
                McpServerService.start(context)
            } catch (_: Exception) {
                // e.g. ForegroundServiceStartNotAllowedException: the user can start it from the app.
            }
        }
    }
}
