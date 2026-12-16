package com.github.kimqjaj.phonemcp.linux

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import com.github.kimqjaj.phonemcp.core.linux.ProotCommand
import com.github.kimqjaj.phonemcp.core.linux.UrlOpener
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * The single in-app terminal: a bash shell inside Ubuntu (via proot). Lives as long as the
 * process so switching tabs keeps the shell and its scrollback. Main thread only.
 */
object LinuxTerminal {
    private var session: TerminalSession? = null
    private var view: TerminalView? = null
    private lateinit var appContext: Context
    private val main = Handler(Looper.getMainLooper())

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    /** Bumped whenever the screen text changes, so the setup screen can look for completion markers. */
    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes

    /** Watches for links that `xdg-open` inside Ubuntu asks us to open. Kept referenced so it is not GC'd. */
    private var urlWatcher: FileObserver? = null

    private fun watchUrlRequests(env: LinuxEnvironment) {
        if (urlWatcher != null) return
        val dir = env.guestFile(UrlOpener.DIR).apply { mkdirs() }
        urlWatcher = object : FileObserver(dir, MOVED_TO or CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                if (path != UrlOpener.REQUEST_NAME) return
                val f = File(dir, UrlOpener.REQUEST_NAME)
                val url = runCatching { f.readText().trim() }.getOrNull()
                f.delete()
                if (url != null && UrlOpener.isOpenable(url)) main.post { openUrl(url) }
            }
        }.also { it.startWatching() }
    }

    private fun openUrl(url: String) {
        try {
            appContext.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            // No browser, or a background start was blocked: the terminal tab still offers the link.
        }
    }

    fun session(ctx: Context, env: LinuxEnvironment): TerminalSession {
        appContext = ctx.applicationContext
        session?.let { if (_running.value) return it }
        val args = env.prootArgs()
        watchUrlRequests(env)
        val hostEnv = ProotCommand.hostEnv(env.paths).map { (k, v) -> "$k=$v" }
        val s = TerminalSession(env.paths.proot, env.rootfs.path, args.toTypedArray(), hostEnv.toTypedArray(), 5000, client)
        session = s
        _running.value = true
        return s
    }

    fun attach(v: TerminalView, ctx: Context, env: LinuxEnvironment) {
        view = v
        v.attachSession(session(ctx, env))
    }

    fun detach(v: TerminalView) {
        if (view === v) view = null
    }

    /**
     * Types [command] and Enter. Starts the shell first if it is not running; if the terminal tab
     * was never shown, the emulator gets a default size so the shell can start without a view.
     */
    fun run(ctx: Context, env: LinuxEnvironment, command: String) {
        val s = session(ctx, env)
        if (s.emulator == null) s.updateSize(DEFAULT_COLUMNS, DEFAULT_ROWS, 10, 20)
        s.write(command + "\r")
    }

    /** Pastes the clipboard into the shell (bracketed paste aware, like a long-press paste). */
    fun paste() {
        val s = session ?: return
        val clip = appContext.getSystemService(ClipboardManager::class.java).primaryClip ?: return
        val text = clip.getItemAt(0)?.coerceToText(appContext)?.toString() ?: return
        s.emulator?.paste(text)
    }

    /** Sends raw input such as Ctrl+C ("\u0003"). */
    fun send(text: String) {
        session?.write(text)
    }

    /** Full scrollback + screen text with wrapped lines joined, or "" before the shell starts. */
    fun transcript(): String = session?.emulator?.screen?.transcriptTextWithFullLinesJoined ?: ""

    /** Ends the shell (and everything started from it, thanks to --kill-on-exit). */
    fun stop() {
        session?.finishIfRunning()
    }

    private val client = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            view?.onScreenUpdated()
            _changes.value = _changes.value + 1
        }
        override fun onTitleChanged(changedSession: TerminalSession) = Unit
        override fun onSessionFinished(finishedSession: TerminalSession) {
            if (finishedSession === session) {
                _running.value = false
                main.post { view?.onScreenUpdated() }
            }
        }
        override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
            appContext.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("terminal", text))
        }
        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            val clip = appContext.getSystemService(ClipboardManager::class.java).primaryClip ?: return
            val text = clip.getItemAt(0)?.coerceToText(appContext)?.toString() ?: return
            session?.emulator?.paste(text)
        }
        override fun onBell(session: TerminalSession) = Unit
        override fun onColorsChanged(session: TerminalSession) = Unit
        override fun onTerminalCursorStateChange(state: Boolean) = Unit
        override fun getTerminalCursorStyle(): Int = TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE
        override fun logError(tag: String?, message: String?) = Unit
        override fun logWarn(tag: String?, message: String?) = Unit
        override fun logInfo(tag: String?, message: String?) = Unit
        override fun logDebug(tag: String?, message: String?) = Unit
        override fun logVerbose(tag: String?, message: String?) = Unit
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) = Unit
        override fun logStackTrace(tag: String?, e: Exception?) = Unit
    }

    private const val DEFAULT_COLUMNS = 80
    private const val DEFAULT_ROWS = 30
}
