package com.github.kimqjaj.phonemcp.service

import com.github.kimqjaj.phonemcp.core.net.NetAddress
import com.github.kimqjaj.phonemcp.core.net.NetAddresses
import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkInfo {
    /** IPv4 addresses of interfaces that are up (Wi-Fi, Tailscale tun, ...), Tailscale first. */
    fun addresses(): List<NetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { ni ->
                ni.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    .map { NetAddress(ni.name, it.hostAddress.orEmpty(), NetAddresses.classify(ni.name, it.hostAddress.orEmpty())) }
            }
            .let(NetAddresses::sort)
    }.getOrDefault(emptyList())
}
