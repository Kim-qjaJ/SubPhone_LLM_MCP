package com.github.kimqjaj.phonemcp.core.net

enum class AddressKind { TAILSCALE, WIFI, OTHER }

data class NetAddress(val interfaceName: String, val ip: String, val kind: AddressKind)

object NetAddresses {
    /** Tailscale hands out IPv4 addresses from the CGNAT range 100.64.0.0/10. */
    fun isTailscale(ip: String): Boolean {
        val p = ip.split('.')
        if (p.size != 4) return false
        val a = p[0].toIntOrNull() ?: return false
        val b = p[1].toIntOrNull() ?: return false
        return a == 100 && b in 64..127
    }

    fun classify(interfaceName: String, ip: String): AddressKind = when {
        isTailscale(ip) -> AddressKind.TAILSCALE
        interfaceName.startsWith("wlan") || interfaceName.startsWith("swlan") -> AddressKind.WIFI
        else -> AddressKind.OTHER
    }

    /** Tailscale first, then Wi-Fi, then the rest. */
    fun sort(list: List<NetAddress>): List<NetAddress> = list.sortedBy { it.kind.ordinal }

    fun mcpUrl(ip: String, port: Int) = "http://$ip:$port/mcp"

    fun claudeCommand(ip: String, port: Int, token: String) =
        "claude mcp add --transport http phone ${mcpUrl(ip, port)} --header \"Authorization: Bearer $token\""
}
