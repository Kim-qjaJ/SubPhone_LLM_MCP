package com.github.kimqjaj.phonemcp.ui

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.github.kimqjaj.phonemcp.accessibility.AccessibilityBridge
import com.github.kimqjaj.phonemcp.core.log.LogEntry
import com.github.kimqjaj.phonemcp.core.net.AddressKind
import com.github.kimqjaj.phonemcp.core.net.NetAddresses
import com.github.kimqjaj.phonemcp.core.setup.AgentSetup
import com.github.kimqjaj.phonemcp.data.AppSettings
import com.github.kimqjaj.phonemcp.graph
import com.github.kimqjaj.phonemcp.service.McpServerService
import com.github.kimqjaj.phonemcp.service.NetworkInfo
import com.github.kimqjaj.phonemcp.service.ServerStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val OkColor = Color(0xFF2E7D32)
private val BadColor = Color(0xFFC62828)

@Composable
fun MainScreen() {
    val ctx = LocalContext.current
    val g = ctx.graph
    val status by McpServerService.status.collectAsState()
    val port by g.settings.port.collectAsState()
    val autoStart by g.settings.autoStart.collectAsState()
    val token by g.tokens.token.collectAsState()
    val accessibilityOn by AccessibilityBridge.connected.collectAsState()
    val log by g.log.entries.collectAsState()

    // Re-read permission state and IPs whenever the screen comes back (user may return from Settings).
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeTick++ }
    val addresses = remember(resumeTick, status) { NetworkInfo.addresses() }
    val notifOk = remember(resumeTick) { Permissions.notificationsGranted(ctx) }
    val batteryOk = remember(resumeTick) { Permissions.batteryUnrestricted(ctx) }
    val lanOk = remember(resumeTick) { Permissions.localNetworkGranted(ctx) }
    val termuxOk = remember(resumeTick) { Permissions.isInstalled(ctx, AgentSetup.TERMUX_PACKAGE) }
    val termuxBootOk = remember(resumeTick) { Permissions.isInstalled(ctx, AgentSetup.TERMUX_BOOT_PACKAGE) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { resumeTick++ }

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    Scaffold { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("Phone MCP", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("이 폰을 MCP 서버로 열어 Claude가 화면을 읽고 조작하게 합니다.", style = MaterialTheme.typography.bodySmall)
            }

            item {
                ServerCard(
                    status = status,
                    port = port,
                    autoStart = autoStart,
                    onToggle = { on ->
                        if (on) {
                            if (!notifOk && Build.VERSION.SDK_INT >= 33) {
                                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            McpServerService.start(ctx)
                        } else {
                            McpServerService.stop(ctx)
                        }
                    },
                    onPortSave = { p ->
                        if (p in AppSettings.MIN_PORT..AppSettings.MAX_PORT) {
                            g.settings.setPort(p)
                            toast("포트를 $p 로 저장했습니다")
                        } else {
                            toast("포트는 ${AppSettings.MIN_PORT}~${AppSettings.MAX_PORT} 사이여야 합니다")
                        }
                    },
                    onAutoStart = g.settings::setAutoStart,
                )
            }

            item {
                ConnectionCard(
                    addresses = addresses.map { it.kind to it.ip },
                    port = port,
                    token = token,
                    onCopy = { label, text, sensitive ->
                        Permissions.copy(ctx, label, text, sensitive)
                        toast("$label 복사됨")
                    },
                    onRegenerate = {
                        g.tokens.regenerate()
                        toast("새 토큰을 만들었습니다. 클라이언트 설정도 바꿔야 합니다.")
                    },
                )
            }

            item {
                PermissionsCard(
                    accessibilityOn = accessibilityOn,
                    notifOk = notifOk,
                    batteryOk = batteryOk,
                    lanOk = lanOk,
                    onAccessibility = { Permissions.openAccessibilitySettings(ctx) },
                    onAppDetails = { Permissions.openAppDetails(ctx) },
                    onNotifications = {
                        if (Build.VERSION.SDK_INT >= 33) permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else Permissions.openNotificationSettings(ctx)
                    },
                    onBattery = { Permissions.requestBatteryUnrestricted(ctx) },
                    onLan = {
                        if (Build.VERSION.SDK_INT >= 33) permissionLauncher.launch(Manifest.permission.NEARBY_WIFI_DEVICES)
                    },
                )
            }

            item {
                AgentSetupCard(
                    termuxInstalled = termuxOk,
                    bootInstalled = termuxBootOk,
                    serverRunning = status is ServerStatus.Running,
                    onOpenUrl = { Permissions.openUrl(ctx, it) },
                    onCopy = { label, text, sensitive ->
                        Permissions.copy(ctx, label, text, sensitive)
                        toast("$label 복사됨")
                    },
                    token = token,
                    onLaunch = { pkg -> if (!Permissions.launchApp(ctx, pkg)) toast("앱을 열 수 없습니다") },
                )
            }

            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("최근 요청 (${log.size}/50)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = g.log::clear, enabled = log.isNotEmpty()) { Text("지우기") }
                }
            }
            if (log.isEmpty()) {
                item { Text("아직 요청이 없습니다.", style = MaterialTheme.typography.bodySmall) }
            }
            items(log, key = { "${it.timeMillis}-${it.name}-${it.hashCode()}" }) { LogRow(it) }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun ServerCard(
    status: ServerStatus,
    port: Int,
    autoStart: Boolean,
    onToggle: (Boolean) -> Unit,
    onPortSave: (Int) -> Unit,
    onAutoStart: (Boolean) -> Unit,
) {
    val running = status is ServerStatus.Running || status is ServerStatus.Starting
    SectionCard("서버") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val (label, color) = when (status) {
                    is ServerStatus.Running -> "실행 중 · 포트 ${status.port}" to OkColor
                    is ServerStatus.Starting -> "시작 중…" to MaterialTheme.colorScheme.onSurface
                    is ServerStatus.Failed -> "오류" to BadColor
                    ServerStatus.Stopped -> "중지됨 (포트 닫힘)" to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(label, color = color, fontWeight = FontWeight.SemiBold)
                if (status is ServerStatus.Failed) Text(status.message, color = BadColor, style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = running, onCheckedChange = onToggle)
        }

        var portText by remember(port) { mutableStateOf(port.toString()) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = portText,
                onValueChange = { v -> portText = v.filter(Char::isDigit).take(5) },
                label = { Text("포트") },
                singleLine = true,
                enabled = !running,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(
                onClick = { onPortSave(portText.toIntOrNull() ?: -1) },
                enabled = !running && portText != port.toString(),
            ) { Text("저장") }
        }
        if (running) Text("포트를 바꾸려면 서버를 먼저 끄세요.", style = MaterialTheme.typography.bodySmall)

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("부팅 시 자동 시작")
                Text("재부팅 후 잠금 해제되면 서버를 켭니다", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = autoStart, onCheckedChange = onAutoStart)
        }
    }
}

@Composable
private fun ConnectionCard(
    addresses: List<Pair<AddressKind, String>>,
    port: Int,
    token: String,
    onCopy: (label: String, text: String, sensitive: Boolean) -> Unit,
    onRegenerate: () -> Unit,
) {
    var showToken by remember { mutableStateOf(false) }
    var confirmRegen by remember { mutableStateOf(false) }

    SectionCard("연결 정보") {
        if (addresses.isEmpty()) {
            Text("사용 가능한 네트워크가 없습니다. Wi-Fi 또는 Tailscale을 켜세요.", color = BadColor)
        }
        addresses.forEach { (kind, ip) ->
            val kindLabel = when (kind) {
                AddressKind.TAILSCALE -> "Tailscale (권장)"
                AddressKind.WIFI -> "Wi-Fi"
                AddressKind.OTHER -> "기타"
            }
            Column {
                Text(kindLabel, style = MaterialTheme.typography.labelMedium)
                Text(NetAddresses.mcpUrl(ip, port), fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                Row {
                    TextButton(onClick = { onCopy("URL", NetAddresses.mcpUrl(ip, port), false) }) { Text("URL 복사") }
                    TextButton(onClick = { onCopy("claude mcp add 명령", NetAddresses.claudeCommand(ip, port, token), true) }) {
                        Text("claude mcp add 명령 복사")
                    }
                }
            }
        }
        HorizontalDivider()
        Text("인증 토큰", style = MaterialTheme.typography.labelMedium)
        Text(
            if (showToken) token else "•".repeat(24),
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
        )
        Row {
            TextButton(onClick = { showToken = !showToken }) { Text(if (showToken) "가리기" else "보기") }
            TextButton(onClick = { onCopy("토큰", token, true) }) { Text("복사") }
            TextButton(onClick = { confirmRegen = true }) { Text("재생성") }
        }
    }

    if (confirmRegen) {
        AlertDialog(
            onDismissRequest = { confirmRegen = false },
            title = { Text("토큰을 재생성할까요?") },
            text = { Text("기존 토큰은 즉시 무효가 됩니다. 등록된 Claude Code·Desktop 설정을 새 토큰으로 바꿔야 합니다.") },
            confirmButton = { TextButton(onClick = { confirmRegen = false; onRegenerate() }) { Text("재생성") } },
            dismissButton = { TextButton(onClick = { confirmRegen = false }) { Text("취소") } },
        )
    }
}

@Composable
private fun PermissionRow(title: String, ok: Boolean, detail: String, action: String, onAction: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text((if (ok) "✓ " else "✗ ") + title, color = if (ok) OkColor else BadColor, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        if (!ok) FilledTonalButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun PermissionsCard(
    accessibilityOn: Boolean,
    notifOk: Boolean,
    batteryOk: Boolean,
    lanOk: Boolean,
    onAccessibility: () -> Unit,
    onAppDetails: () -> Unit,
    onNotifications: () -> Unit,
    onBattery: () -> Unit,
    onLan: () -> Unit,
) {
    SectionCard("권한") {
        PermissionRow(
            "접근성 서비스", accessibilityOn,
            if (accessibilityOn) "화면 읽기·조작 가능" else "설정 > 접근성 > 설치된 앱 > Phone MCP 를 켜세요",
            "설정 열기", onAccessibility,
        )
        if (!accessibilityOn) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("스위치가 회색으로 막혀 있나요?", fontWeight = FontWeight.SemiBold)
                    Text(
                        "직접 설치(사이드로드)한 앱은 먼저 '제한된 설정 허용'이 필요합니다: " +
                            "설정 > 애플리케이션 > Phone MCP > 우상단 ⋮ > '제한된 설정 허용' 후 다시 접근성을 켜세요.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = onAppDetails) { Text("앱 정보 열기") }
                }
            }
        }
        PermissionRow(
            "알림", notifOk,
            "서버 상주 알림(IP·중지 버튼) 표시",
            "허용", onNotifications,
        )
        PermissionRow(
            "배터리 최적화 제외", batteryOk,
            "삼성: 설정 > 애플리케이션 > Phone MCP > 배터리 > '제한 없음'도 함께 설정하세요",
            "제외 요청", onBattery,
        )
        if (Build.VERSION.SDK_INT >= 33) {
            PermissionRow(
                "근처 기기(로컬 네트워크)", lanOk,
                "Android 16+ 로컬 네트워크 보호가 적용되면 LAN/Tailscale 접속 수신에 필요합니다",
                "허용", onLan,
            )
        }
    }
}

@Composable
private fun SetupStep(n: Int, title: String, done: Boolean?, detail: String, actions: @Composable () -> Unit) {
    Column {
        val mark = if (done == true) "✓" else "$n."
        Text(
            "$mark $title",
            fontWeight = FontWeight.SemiBold,
            color = if (done == true) OkColor else MaterialTheme.colorScheme.onSurface,
        )
        Text(detail, style = MaterialTheme.typography.bodySmall)
        Row { actions() }
    }
}

/** Guides installing Termux and running setup/install.sh, which sets up Claude Code + the Discord bot on this phone. */
@Composable
private fun AgentSetupCard(
    termuxInstalled: Boolean,
    bootInstalled: Boolean,
    serverRunning: Boolean,
    token: String,
    onOpenUrl: (String) -> Unit,
    onCopy: (label: String, text: String, sensitive: Boolean) -> Unit,
    onLaunch: (String) -> Unit,
) {
    SectionCard("PC 없이 쓰기 (디스코드 봇)") {
        Text(
            "이 폰 안에서 Claude Code를 돌리고, 디스코드로 명령을 보내 폰을 조작합니다. " +
                "Claude 계정과 디스코드 봇 토큰이 필요합니다.",
            style = MaterialTheme.typography.bodySmall,
        )
        SetupStep(
            1, "Termux 설치", termuxInstalled,
            if (termuxInstalled) "설치됨"
            else "GitHub 릴리스에서 arm64-v8a APK를 받으세요 (Play 스토어 버전은 쓰지 마세요).",
        ) {
            if (!termuxInstalled) TextButton(onClick = { onOpenUrl(AgentSetup.TERMUX_RELEASES) }) { Text("다운로드 페이지") }
        }
        SetupStep(
            2, "설치 명령 실행", null,
            "명령을 복사해 Termux에 붙여넣고 Enter. 10~20분 걸리며, 중간에 디스코드 봇 토큰과 MCP 토큰을 묻습니다." +
                if (serverRunning) "" else "\n먼저 위에서 서버를 켜 두세요.",
        ) {
            TextButton(onClick = { onCopy("설치 명령", AgentSetup.installCommand(), false) }) { Text("명령 복사") }
            TextButton(onClick = { onLaunch(AgentSetup.TERMUX_PACKAGE) }, enabled = termuxInstalled) { Text("Termux 열기") }
        }
        SetupStep(3, "MCP 토큰 붙여넣기", null, "설치 중 'MCP 토큰:'이 나오면 복사해서 붙여넣으세요.") {
            TextButton(onClick = { onCopy("토큰", token, true) }) { Text("토큰 복사") }
        }
        SetupStep(
            4, "재부팅 후 자동 실행 (선택)", bootInstalled,
            "Termux:Boot를 설치하고 한 번 열어 두세요. Termux·Termux:Boot 둘 다 배터리 '제한 없음'으로.",
        ) {
            if (bootInstalled) TextButton(onClick = { onLaunch(AgentSetup.TERMUX_BOOT_PACKAGE) }) { Text("Termux:Boot 열기") }
            else TextButton(onClick = { onOpenUrl(AgentSetup.TERMUX_BOOT_RELEASES) }) { Text("다운로드 페이지") }
        }
        TextButton(onClick = { onOpenUrl(AgentSetup.GUIDE_URL) }) { Text("자세한 설명 (GitHub)") }
    }
}

private val timeFormat =SimpleDateFormat("HH:mm:ss", Locale.ROOT)

@Composable
private fun LogRow(e: LogEntry) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            timeFormat.format(Date(e.timeMillis)),
            fontFamily = FontFamily.Monospace, fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Text(if (e.success) "✓" else "✗", color = if (e.success) OkColor else BadColor, fontSize = 12.sp)
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(
                e.name + if (e.durationMs > 0) " · ${e.durationMs}ms" else "",
                fontWeight = FontWeight.SemiBold, fontSize = 12.sp,
            )
            if (e.summary.isNotEmpty()) Text(e.summary, fontSize = 12.sp, maxLines = 2)
        }
    }
}
