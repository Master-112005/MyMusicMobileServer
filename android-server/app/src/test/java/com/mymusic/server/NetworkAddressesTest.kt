package com.mymusic.server

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkAddressesTest {
    private fun addr(text: String): Inet4Address = InetAddress.getByName(text) as Inet4Address

    private fun iface(name: String, vararg addresses: String, up: Boolean = true) =
        InterfaceInfo(name, up, addresses.map(::addr))

    @Test
    fun prefersTailscaleForTailscaleAndWifiForLan() {
        val result = NetworkAddresses.detect(
            listOf(
                iface("rmnet_data0", "100.64.5.6"),
                iface("wlan0", "192.168.1.25"),
                iface("tun0", "100.101.102.103"),
            ),
        )
        assertEquals("192.168.1.25", result.lanIp)
        assertEquals("100.101.102.103", result.tailscaleIp)
    }

    @Test
    fun mobileDataCgnatIsNotTreatedAsTailscaleOrLan() {
        val result = NetworkAddresses.detect(
            listOf(
                iface("rmnet_data0", "100.64.5.6", "10.20.30.40"),
            ),
        )
        assertEquals(null, result.lanIp)
        assertEquals(null, result.tailscaleIp)
    }

    @Test
    fun vpnAddressSuppliesTailscaleWhenNoTunInterfaceIsVisible() {
        val result = NetworkAddresses.detect(
            listOf(iface("wlan0", "10.0.0.42")),
            vpnAddresses = listOf(addr("100.80.1.2")),
        )
        assertEquals("10.0.0.42", result.lanIp)
        assertEquals("100.80.1.2", result.tailscaleIp)
    }

    @Test
    fun fallsBackToAnotherPrivateAdapterAndSkipsDownOrPublicAddresses() {
        val result = NetworkAddresses.detect(
            listOf(
                iface("wlan0", "192.168.1.9", up = false),
                iface("v4-rmnet0", "10.1.2.3"),
                iface("usb0", "8.8.8.8", "172.20.0.8"),
                iface("dummy0", "127.0.0.1"),
            ),
        )
        assertEquals("172.20.0.8", result.lanIp)
        assertEquals(null, result.tailscaleIp)
    }

    @Test
    fun privateAndTailscaleRangesMatchServerRules() {
        assertTrue(NetworkAddresses.isPrivateLanIpv4(addr("10.0.0.1")))
        assertTrue(NetworkAddresses.isPrivateLanIpv4(addr("172.16.0.1")))
        assertTrue(NetworkAddresses.isPrivateLanIpv4(addr("172.31.255.254")))
        assertTrue(NetworkAddresses.isPrivateLanIpv4(addr("192.168.1.1")))
        assertFalse(NetworkAddresses.isPrivateLanIpv4(addr("172.32.0.1")))
        assertFalse(NetworkAddresses.isPrivateLanIpv4(addr("8.8.8.8")))
        assertFalse(NetworkAddresses.isPrivateLanIpv4(addr("100.64.0.1")))

        assertTrue(NetworkAddresses.isTailscaleIpv4(addr("100.64.0.1")))
        assertTrue(NetworkAddresses.isTailscaleIpv4(addr("100.127.255.254")))
        assertFalse(NetworkAddresses.isTailscaleIpv4(addr("100.63.255.255")))
        assertFalse(NetworkAddresses.isTailscaleIpv4(addr("100.128.0.1")))
        assertTrue(NetworkAddresses.isTailscaleInterface("tun0"))
        assertTrue(NetworkAddresses.isTailscaleInterface("tailscale0"))
        assertFalse(NetworkAddresses.isTailscaleInterface("wlan0"))
    }
}
