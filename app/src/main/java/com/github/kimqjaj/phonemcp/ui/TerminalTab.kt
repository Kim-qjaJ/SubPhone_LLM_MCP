package com.github.kimqjaj.phonemcp.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.background
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import com.github.kimqjaj.phonemcp.core.linux.UrlOpener
import com.github.kimqjaj.phonemcp.linux.LinuxEnvironment
import com.github.kimqjaj.phonemcp.linux.LinuxTerminal
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/** The in-app Linux terminal. Tap it to show the keyboard. */
@Composable
fun TerminalTab(env: LinuxEnvironment) {
    if (!env.isInstalled) {
        Text(
            "먼저 '간편 설치' 탭에서 1단계(리눅스 설치)를 진행하세요.",
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    val running by LinuxTerminal.running.collectAsState()
    val changes by LinuxTerminal.changes.collectAsState()
    val ctx = LocalContext.current
    // A link in recent output (login pages): offer to open it, for CLIs that only print it.
    val link = remember(changes) { UrlOpener.lastUrl(LinuxTerminal.transcript()) }
    Column(Modifier.fillMaxSize().imePadding()) {
        if (link != null) {
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "🔗 " + link.removePrefix("https://").removePrefix("http://"),
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = { Permissions.openUrl(ctx, link) }) { Text("열기") }
                TextButton(onClick = { Permissions.copy(ctx, "링크", link) }) { Text("복사") }
            }
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { ctx -> createTerminalView(ctx, env) },
            onRelease = { LinuxTerminal.detach(it) },
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            KeyButton("Enter") { LinuxTerminal.send("\r") }
            KeyButton("↑") { LinuxTerminal.send("\u001b[A") }
            KeyButton("↓") { LinuxTerminal.send("\u001b[B") }
            KeyButton("←") { LinuxTerminal.send("\u001b[D") }
            KeyButton("→") { LinuxTerminal.send("\u001b[C") }
            KeyButton("붙여넣기") { LinuxTerminal.paste() }
            KeyButton("Esc") { LinuxTerminal.send("\u001b") }
            KeyButton("Ctrl+C") { LinuxTerminal.send("\u0003") }
            KeyButton("Tab") { LinuxTerminal.send("\t") }
            if (!running) Text("셸이 종료됨 — 탭을 다시 열면 새로 시작", modifier = Modifier.padding(8.dp))
        }
    }
}

@Composable
private fun KeyButton(label: String, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick) { Text(label) }
}

@SuppressLint("ClickableViewAccessibility")
private fun createTerminalView(ctx: Context, env: LinuxEnvironment): TerminalView {
    val view = TerminalView(ctx, null)
    view.setBackgroundColor(android.graphics.Color.BLACK) // the renderer leaves default-colored cells transparent
    view.setTextSize((13 * ctx.resources.displayMetrics.scaledDensity).toInt())
    view.isFocusable = true
    view.isFocusableInTouchMode = true
    view.setTerminalViewClient(ViewClient(view))
    LinuxTerminal.attach(view, ctx, env)
    view.requestFocus()
    return view
}

private class ViewClient(private val view: TerminalView) : TerminalViewClient {
    override fun onScale(scale: Float): Float = scale
    override fun onSingleTapUp(e: MotionEvent) {
        view.requestFocus()
        view.context.getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
    }
    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = true
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) = Unit
    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
    override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
    override fun onLongPress(event: MotionEvent) = false
    override fun readControlKey() = false
    override fun readAltKey() = false
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false
    override fun onEmulatorSet() = Unit
    override fun logError(tag: String?, message: String?) = Unit
    override fun logWarn(tag: String?, message: String?) = Unit
    override fun logInfo(tag: String?, message: String?) = Unit
    override fun logDebug(tag: String?, message: String?) = Unit
    override fun logVerbose(tag: String?, message: String?) = Unit
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) = Unit
    override fun logStackTrace(tag: String?, e: Exception?) = Unit
}
