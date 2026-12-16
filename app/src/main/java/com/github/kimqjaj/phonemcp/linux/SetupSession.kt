package com.github.kimqjaj.phonemcp.linux

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.github.kimqjaj.phonemcp.core.linux.SetupSteps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** State of a command typed into the terminal by a setup button. */
sealed interface StepState {
    data object Running : StepState
    data class Finished(val exitCode: Int) : StepState
}

/**
 * Setup progress that must survive switching tabs: the Linux download/unpack job and the
 * terminal steps started from the setup screen. Process-wide, main thread.
 */
object SetupSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var installing by mutableStateOf(false)
        private set
    var progress by mutableStateOf<LinuxEnvironment.Progress?>(null)
        private set
    var installError by mutableStateOf<String?>(null)
        private set
    /** Bumped when something on disk may have changed (install finished, step finished). */
    var version by mutableIntStateOf(0)
        private set

    private val runIds = mutableStateMapOf<String, String>()
    private val states = mutableStateMapOf<String, StepState>()
    private var counter = 0

    init {
        // Watch for completion markers even while the setup tab is not on screen.
        scope.launch { LinuxTerminal.changes.collect { refresh() } }
    }

    fun install(env: LinuxEnvironment) {
        if (installing) return
        installing = true; installError = null; progress = null
        scope.launch {
            try {
                env.install { p -> scope.launch { progress = p } }
            } catch (e: Exception) {
                installError = "설치 실패: ${e.message}"
            } finally {
                installing = false; version++
            }
        }
    }

    fun uninstall(env: LinuxEnvironment) {
        LinuxTerminal.stop()
        scope.launch { env.uninstall(); runIds.clear(); states.clear(); version++ }
    }

    /** Types [command] into the terminal with a completion marker, tracked under [key]. */
    fun runStep(ctx: Context, env: LinuxEnvironment, key: String, command: String) {
        val runId = "${key}_${++counter}"
        runIds[key] = runId
        states[runId] = StepState.Running
        LinuxTerminal.run(ctx, env, SetupSteps.withDoneMarker(command, runId))
    }

    fun stateOf(key: String): StepState? = runIds[key]?.let { states[it] }

    /** Checks the terminal output for completion markers of running steps. */
    fun refresh() {
        val running = states.filterValues { it is StepState.Running }.keys
        if (running.isEmpty()) return
        val transcript = LinuxTerminal.transcript()
        for (runId in running) {
            SetupSteps.exitCode(transcript, runId)?.let { states[runId] = StepState.Finished(it); version++ }
        }
    }
}
