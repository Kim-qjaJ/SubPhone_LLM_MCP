package com.github.kimqjaj.phonemcp.linux

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.github.kimqjaj.phonemcp.core.linux.BotSetup
import com.github.kimqjaj.phonemcp.core.linux.McpRegistration
import com.github.kimqjaj.phonemcp.core.linux.ProotCommand
import com.github.kimqjaj.phonemcp.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs the Discord bot inside the app's Ubuntu and restarts it when it exits. Lives in the app
 * process, which McpServerService (foreground service) keeps alive; the service starts it when
 * the user turned the bot on, so it also comes back after a reboot.
 */
object BotRunner {
    private const val MAX_LOG_LINES = 200
    private const val RESTART_DELAY_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var process: Process? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log

    fun isConfigured(env: LinuxEnvironment): Boolean = env.isInstalled &&
        env.guestFile(BotSetup.ENV_FILE).exists() && env.guestFile(BotSetup.DEPS_MARKER).exists()

    val active: Boolean get() = job?.isActive == true

    @Synchronized
    fun start(ctx: Context) {
        if (job?.isActive == true) return
        val g = ctx.applicationContext.graph
        val env = g.linux
        linux = env
        if (!isConfigured(env)) {
            append("봇 설정이 끝나지 않아 시작하지 않았습니다 (간편 설치의 봇 단계를 확인하세요).")
            return
        }
        job = scope.launch {
            while (isActive) {
                killNode(env) // a bot left over from an earlier app process would answer twice
                // Current token every start, so a regenerated token reaches the bot without re-setup.
                env.writeGuestFile(McpRegistration.TOKEN_FILE, g.tokens.token.value, private = true)
                // Bot code from this APK, so an app update also updates the bot (settings/.env stay).
                runCatching { env.installBotFiles() }.onFailure { append("봇 파일 갱신 실패: ${it.message}") }
                val pb = ProcessBuilder(env.prootArgs(BotSetup.runCommand(g.settings.port.value)))
                    .directory(env.rootfs)
                    .redirectErrorStream(true)
                pb.environment().putAll(ProotCommand.hostEnv(env.paths))
                val p = try {
                    pb.start()
                } catch (e: Exception) {
                    append("봇 시작 실패: ${e.message}")
                    null
                }
                if (p != null) {
                    process = p
                    _running.value = true
                    append("— 봇 시작 —")
                    runCatching { p.inputStream.bufferedReader().forEachLine(::append) }
                    val code = runCatching { p.waitFor() }.getOrDefault(-1)
                    process = null
                    _running.value = false
                    append("— 봇 종료 (코드 $code) —")
                }
                if (!isActive) break
                append("10초 뒤 다시 시작합니다.")
                delay(RESTART_DELAY_MS)
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        linux?.let(::killNode)
        process?.let { p ->
            scope.launch {
                p.destroy()
                if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
            }
        }
        process = null
        _running.value = false
    }

    private var linux: LinuxEnvironment? = null

    /** Kills the bot's node process by its PID file, after checking the PID really is our bot. */
    private fun killNode(env: LinuxEnvironment) {
        val f = env.guestFile(BotSetup.PID_FILE)
        val pid = runCatching { f.readText().trim().toInt() }.getOrNull() ?: return
        val cmdline = runCatching { File("/proc/$pid/cmdline").readText() }.getOrNull()
        if (cmdline != null && cmdline.contains("index.mjs")) {
            runCatching { Os.kill(pid, OsConstants.SIGKILL) }
        }
        f.delete()
    }

    private fun append(line: String) {
        _log.value = (_log.value + line).takeLast(MAX_LOG_LINES)
    }
}
