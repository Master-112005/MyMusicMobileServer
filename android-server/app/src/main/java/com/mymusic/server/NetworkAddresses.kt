package com.mymusic.server

import java.net.Inet4Address

/** One network interface as seen by [NetworkAddresses]. */
data class InterfaceInfo(
    val name: String,
    val isUp: Boolean,
    val addresses: List<Inet4Address>,
)

/** Addresses advertised to the Rust server (empty strings mean "absent"). */
data class DetectedNetwork(
    val lanIp: String?,
    val tailscaleIp: String?,
)

/**
 * Pure address selection shared by the live network monitor and unit tests.
 *
 * Rules:
 * - Tailscale: 100.64.0.0/10 on a tun/tailscale/wireguard interface (or a VPN
 *   network reported by ConnectivityManager). Mobile-data CGNAT addresses on
 *   `rmnet*` interfaces are ignored.
 * - Wi-Fi: RFC 1918 address on a real Wi-Fi/Ethernet interface, preferring
 *   `wlan*`/`wifi*`/`eth*` over other adapters and skipping mobile data.
 */
object NetworkAddresses {
    private val tailscaleInterfacePrefixes = listOf("tun", "tailscale", "wg")
    private val preferredLanPrefixes = listOf("wlan", "wifi", "swlan", "eth", "en", "ap")
    private val mobileInterfacePrefixes =
        listOf("rmnet", "ccmni", "pdp", "clat", "dummy", "v4-", "sit", "ip6tnl", "p2p")

    fun isPrivateLanIpv4(ip: Inet4Address): Boolean {
        val octets = ip.address
        if (octets.size != 4) return false
        val a = octets[0].toInt() and 0xff
        val b = octets[1].toInt() and 0xff
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }

    fun isTailscaleIpv4(ip: Inet4Address): Boolean {
        val octets = ip.address
        if (octets.size != 4) return false
        val a = octets[0].toInt() and 0xff
        val b = octets[1].toInt() and 0xff
        return a == 100 && b in 64..127
    }

    fun isTailscaleInterface(name: String): Boolean {
        val lower = name.lowercase()
        return tailscaleInterfacePrefixes.any(lower::startsWith)
    }

    fun isMobileInterface(name: String): Boolean {
        val lower = name.lowercase()
        return mobileInterfacePrefixes.any(lower::startsWith)
    }

    fun detect(
        interfaces: List<InterfaceInfo>,
        vpnAddresses: List<Inet4Address> = emptyList(),
    ): DetectedNetwork {
        val tailscale = interfaces
            .asSequence()
            .filter { it.isUp && isTailscaleInterface(it.name) }
            .flatMap { it.addresses.asSequence() }
            .firstOrNull(::isTailscaleIpv4)
            ?: vpnAddresses.firstOrNull(::isTailscaleIpv4)

        val lanCandidates = interfaces
            .asSequence()
            .filter { it.isUp }
            .filter { !isTailscaleInterface(it.name) && !isMobileInterface(it.name) }
            .flatMap { iface ->
                iface.addresses.asSequence()
                    .filter(::isPrivateLanIpv4)
                    .map { iface.name to it }
            }
            .toList()

        val preferred = lanCandidates.firstOrNull { (name, _) ->
            val lower = name.lowercase()
            preferredLanPrefixes.any(lower::startsWith)
        }
        val lan = (preferred ?: lanCandidates.firstOrNull())?.second

        return DetectedNetwork(
            lanIp = lan?.hostAddress?.substringBefore('%'),
            tailscaleIp = tailscale?.hostAddress?.substringBefore('%'),
        )
    }
}
