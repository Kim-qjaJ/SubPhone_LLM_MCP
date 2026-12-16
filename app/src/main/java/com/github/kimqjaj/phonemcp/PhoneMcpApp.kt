package com.github.kimqjaj.phonemcp

import android.app.Application
import android.content.Context
import com.github.kimqjaj.phonemcp.accessibility.AndroidDeviceController
import com.github.kimqjaj.phonemcp.core.log.RequestLog
import com.github.kimqjaj.phonemcp.core.mcp.McpProtocol
import com.github.kimqjaj.phonemcp.core.mcp.ServerInfo
import com.github.kimqjaj.phonemcp.core.tools.PhoneTools
import com.github.kimqjaj.phonemcp.core.tools.ToolSchemas
import com.github.kimqjaj.phonemcp.core.tree.SnapshotRegistry
import com.github.kimqjaj.phonemcp.data.AppSettings
import com.github.kimqjaj.phonemcp.data.TokenStore

class PhoneMcpApp : Application() {
    val graph: AppGraph by lazy { AppGraph(this) }
}

/** Process-wide singletons. */
class AppGraph(context: Context) {
    val settings = AppSettings(context)
    val tokens = TokenStore(context)
    val log = RequestLog(capacity = 50)
    val registry = SnapshotRegistry()
    val device = AndroidDeviceController(context, registry)
    val tools = PhoneTools(device, callTimeoutMs = 30_000)
    val linux = com.github.kimqjaj.phonemcp.linux.LinuxEnvironment(context)

    val versionName: String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "dev"

    val protocol = McpProtocol(
        ServerInfo("phone-mcp", versionName, ToolSchemas.SERVER_INSTRUCTIONS),
        tools,
        // Per-call limit is enforced in PhoneTools; this one also covers waiting for earlier calls.
        toolTimeoutMs = 120_000,
        listener = log,
    )
}

val Context.graph: AppGraph get() = (applicationContext as PhoneMcpApp).graph
