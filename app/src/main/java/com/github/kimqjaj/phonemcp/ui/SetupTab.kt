package com.github.kimqjaj.phonemcp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.github.kimqjaj.phonemcp.linux.LinuxEnvironment
import com.github.kimqjaj.phonemcp.core.linux.McpRegistration
import com.github.kimqjaj.phonemcp.core.linux.SetupSteps
import com.github.kimqjaj.phonemcp.graph
import com.github.kimqjaj.phonemcp.service.McpServerService
import com.github.kimqjaj.phonemcp.service.ServerStatus
import androidx.compose.runtime.collectAsState
import com.github.kimqjaj.phonemcp.linux.LinuxTerminal
import com.github.kimqjaj.phonemcp.linux.SetupSession
import com.github.kimqjaj.phonemcp.linux.StepState
import java.io.File
import java.nio.file.Files

private val Ok = Color(0xFF2E7D32)
private val Bad = Color(0xFFC62828)

/**
 * "간편 설치": every step is a button. Linux is unpacked by the app itself; the rest is typed into
 * the in-app terminal (where the user can watch it), and the button turns green when the command
 * prints its completion marker.
 */
@Composable
fun SetupTab(env: LinuxEnvironment, onShowTerminal: () -> Unit) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    var confirmReset by remember { mutableStateOf(false) }
    val session = SetupSession
    val installing = session.installing
    val progress = session.progress
    val installError = session.installError
    val version = session.version
    // Logins happen in the terminal without a completion marker, so re-check on every terminal change.
    val terminalChanges = LinuxTerminal.changes.collectAsState().value
    val loginStatus = remember(tick, version, terminalChanges) {
        SetupSteps.Ai.entries.associateWith { aiInstalled(env, it) to aiLoggedIn(env, it) }
    }

    fun runStep(key: String, command: String) {
        session.runStep(ctx, env, key, command)
        onShowTerminal()
    }
    fun stateOf(key: String): StepState? = session.stateOf(key)

    val installed = remember(tick, version, installing) { env.isInstalled }
    val nodeOk = remember(tick, version) { guestExists(env, "usr/bin/node") }
    val g = ctx.graph
    val token by g.tokens.token.collectAsState()
    val port by g.settings.port.collectAsState()
    val serverRunning = McpServerService.status.collectAsState().value is ServerStatus.Running

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("간편 설치", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "위에서부터 순서대로 버튼을 누르세요. 진행 과정은 '터미널' 탭에서 볼 수 있습니다. " +
                    "Wi-Fi에서 진행하세요(전체 약 1GB 내려받음).",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        item {
            StepCard(1, "리눅스(Ubuntu) 설치", done = installed && !installing) {
                when {
                    !env.isSupported -> Text("이 기기는 지원하지 않습니다 (arm64 필요).", color = Bad)
                    installing -> {
                        val p = progress
                        Text(
                            when (p) {
                                is LinuxEnvironment.Progress.Downloading ->
                                    "내려받는 중… ${p.bytes / 1_000_000}MB" + if (p.total > 0) " / ${p.total / 1_000_000}MB" else ""
                                is LinuxEnvironment.Progress.Extracting -> "압축 푸는 중… 파일 ${p.entries}개"
                                LinuxEnvironment.Progress.Configuring -> "설정 중…"
                                null -> "준비 중…"
                            },
                        )
                        if (p is LinuxEnvironment.Progress.Downloading && p.total > 0) {
                            LinearProgressIndicator(progress = { p.bytes.toFloat() / p.total }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                    else -> {
                        Text(
                            if (installed) "설치됨. 다시 설치하면 안에 설치한 프로그램과 로그인이 모두 지워집니다."
                            else "Ubuntu 26.04 기본 파일(약 35MB)을 받아 앱 안에 설치합니다.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        installError?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodySmall) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!installed) {
                                FilledTonalButton(onClick = { session.install(env) }) { Text("설치") }
                            } else {
                                OutlinedButton(onClick = { confirmReset = true }) { Text("다시 설치") }
                            }
                        }
                    }
                }
            }
        }

        item {
            StepCard(2, "기본 도구 설치 (Node.js)", done = nodeOk) {
                Text("Ubuntu 안에 Node.js와 필수 도구를 설치합니다. 5~10분 걸립니다.", style = MaterialTheme.typography.bodySmall)
                StepButtons(stateOf("base"), enabled = installed) { runStep("base", SetupSteps.BASE_PACKAGES) }
            }
        }

        item {
            StepCard(3, "AI 설치 (쓸 것만)", done = loginStatus.values.any { it.first }) {
                Text("쓰고 싶은 AI를 설치하세요. 여러 개 설치해도 됩니다.", style = MaterialTheme.typography.bodySmall)
                for (ai in SetupSteps.Ai.entries) {
                    val ok = remember(tick, version, ai) { aiInstalled(env, ai) }
                    Column(Modifier.padding(top = 8.dp)) {
                        Text((if (ok) "✓ " else "") + ai.label, fontWeight = FontWeight.SemiBold, color = if (ok) Ok else Color.Unspecified)
                        StepButtons(stateOf("ai_$ai"), enabled = installed && nodeOk, label = if (ok) "다시 설치" else "설치") {
                            runStep("ai_$ai", ai.installCommand)
                        }
                    }
                }
            }
        }

        item {
            val installedAis = loginStatus.filterValues { it.first }
            StepCard(4, "AI 로그인", done = installedAis.isNotEmpty() && installedAis.values.all { it.second }) {
                Text("버튼을 누르면 터미널에서 로그인이 시작됩니다.", style = MaterialTheme.typography.bodySmall)
                for ((ai, status) in loginStatus) {
                    val (ok, loggedIn) = status
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            (if (loggedIn) "✓ " else "") + ai.label,
                            modifier = Modifier.weight(1f),
                            color = if (loggedIn) Ok else Color.Unspecified,
                            fontWeight = if (loggedIn) FontWeight.SemiBold else null,
                        )
                        TextButton(onClick = { LinuxTerminal.run(ctx, env, ai.loginCommand); onShowTerminal() }, enabled = ok) {
                            Text(if (loggedIn) "다시 로그인" else if (ok) "로그인" else "설치 필요")
                        }
                    }
                }
                Text(
                    "브라우저가 자동으로 열립니다(안 열리면 터미널 위 [열기]). 로그인 후 받은 코드는 터미널의 [붙여넣기] → [Enter].",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item {
            val anyAi = remember(tick, version) { SetupSteps.Ai.entries.any { aiInstalled(env, it) } }
            StepCard(5, "폰 조작 연결 (MCP 등록)", done = null) {
                Text(
                    "설치한 AI 모두가 이 폰의 화면을 읽고 조작할 수 있게 연결합니다. 한 번만 누르면 됩니다. " +
                        "AI를 새로 설치했거나 서버 탭에서 토큰을 바꿨다면 다시 누르세요.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!serverRunning) Text("서버 탭에서 서버를 켜 두세요 (봇이 쓸 때 필요).", color = Bad, style = MaterialTheme.typography.bodySmall)
                StepButtons(stateOf("mcp"), enabled = installed && anyAi, label = "연결") {
                    env.writeGuestFile(McpRegistration.TOKEN_FILE, token, private = true)
                    env.writeGuestFile(McpRegistration.SCRIPT_FILE, McpRegistration.script(McpRegistration.localUrl(port)), private = true)
                    runStep("mcp", "bash ${McpRegistration.SCRIPT_FILE}")
                }
            }
        }

        item {
            StepCard(6, "배터리 제한 풀기", done = remember(tick) { Permissions.batteryUnrestricted(ctx) }) {
                Text(
                    "화면이 꺼져도 봇이 멈추지 않도록 배터리 최적화에서 빼세요. 삼성은 앱 정보 → 배터리 → '제한 없음'도 함께 선택하세요.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { Permissions.requestBatteryUnrestricted(ctx) }) { Text("최적화 제외") }
                    OutlinedButton(onClick = { Permissions.openAppDetails(ctx) }) { Text("앱 정보 열기") }
                }
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("리눅스를 다시 설치할까요?") },
            text = { Text("설치한 Node.js, AI 프로그램, 로그인 정보가 모두 지워집니다.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    session.uninstall(env)
                }) { Text("지우기") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("취소") } },
        )
    }
}

@Composable
private fun StepCard(n: Int, title: String, done: Boolean?, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                (if (done == true) "✓ " else "$n. ") + title,
                style = MaterialTheme.typography.titleMedium,
                color = if (done == true) Ok else Color.Unspecified,
            )
            content()
        }
    }
}

@Composable
private fun StepButtons(state: StepState?, enabled: Boolean, label: String = "실행", onRun: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = onRun, enabled = enabled && state !is StepState.Running) {
            Text(if (state is StepState.Running) "진행 중…" else label)
        }
        when (state) {
            is StepState.Finished -> Text(
                if (state.exitCode == 0) "완료" else "실패 (코드 ${state.exitCode}) — 터미널을 확인하고 다시 누르세요",
                color = if (state.exitCode == 0) Ok else Bad,
                style = MaterialTheme.typography.bodySmall,
            )
            else -> Unit
        }
    }
}

/** Whether a path exists inside the rootfs; symlinks count even when their (guest) target is not resolvable here. */
private fun guestExists(env: LinuxEnvironment, rel: String): Boolean {
    val f = File(env.rootfs, rel)
    return f.exists() || Files.isSymbolicLink(f.toPath())
}

private fun aiInstalled(env: LinuxEnvironment, ai: SetupSteps.Ai): Boolean = guestExists(env, ai.installedMarker.removePrefix("/"))

private fun aiLoggedIn(env: LinuxEnvironment, ai: SetupSteps.Ai): Boolean = guestExists(env, ai.loginMarker.removePrefix("/"))
