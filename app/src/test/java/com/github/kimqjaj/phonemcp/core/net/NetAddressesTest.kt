package com.github.kimqjaj.phonemcp.core.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetAddressesTest {
    @Test fun tailscaleRange() {
        assertTrue(NetAddresses.isTailscale("100.64.0.1"))
        assertTrue(NetAddresses.isTailscale("100.127.255.254"))
        assertFalse(NetAddresses.isTailscale("100.63.0.1"))
        assertFalse(NetAddresses.isTailscale("100.128.0.1"))
        assertFalse(NetAddresses.isTailscale("192.168.0.2"))
    }

    @Test fun classifyAndSort() {
        assertEquals(AddressKind.TAILSCALE, NetAddresses.classify("tun0", "100.101.1.2"))
        assertEquals(AddressKind.WIFI, NetAddresses.classify("wlan0", "192.168.0.5"))
        assertEquals(AddressKind.OTHER, NetAddresses.classify("rmnet_data0", "10.1.2.3"))
        val sorted = NetAddresses.sort(listOf(
            NetAddress("rmnet0", "10.0.0.1", AddressKind.OTHER),
            NetAddress("wlan0", "192.168.0.5", AddressKind.WIFI),
            NetAddress("tun0", "100.100.1.1", AddressKind.TAILSCALE),
        ))
        assertEquals(listOf("tun0", "wlan0", "rmnet0"), sorted.map { it.interfaceName })
    }

    @Test fun claudeCommand() {
        assertEquals(
            "claude mcp add --transport http phone http://100.100.1.1:8765/mcp --header \"Authorization: Bearer abc\"",
            NetAddresses.claudeCommand("100.100.1.1", 8765, "abc"),
        )
    }
}
