package com.github.kimqjaj.phonemcp.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _port = MutableStateFlow(prefs.getInt(KEY_PORT, DEFAULT_PORT))
    val port: StateFlow<Int> = _port

    private val _autoStart = MutableStateFlow(prefs.getBoolean(KEY_AUTO_START, false))
    val autoStart: StateFlow<Boolean> = _autoStart

    /** Whether the user left the server on (restored after app updates). */
    var serverWanted: Boolean
        get() = prefs.getBoolean(KEY_WANTED, false)
        set(v) { prefs.edit().putBoolean(KEY_WANTED, v).apply() }

    /** Whether the user turned the Discord bot on (it then starts together with the server). */
    var botWanted: Boolean
        get() = prefs.getBoolean(KEY_BOT, false)
        set(v) { prefs.edit().putBoolean(KEY_BOT, v).apply() }

    fun setPort(port: Int) {
        require(port in MIN_PORT..MAX_PORT) { "port must be $MIN_PORT..$MAX_PORT" }
        prefs.edit().putInt(KEY_PORT, port).apply()
        _port.value = port
    }

    fun setAutoStart(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_START, enabled).apply()
        _autoStart.value = enabled
    }

    companion object {
        const val DEFAULT_PORT = 8765
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
        private const val KEY_PORT = "port"
        private const val KEY_AUTO_START = "auto_start"
        private const val KEY_WANTED = "server_wanted"
        private const val KEY_BOT = "bot_wanted"
    }
}
