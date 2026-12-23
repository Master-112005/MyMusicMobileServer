package com.mymusic.server

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

/** Reads the current interfaces and notifies when Android's network changes. */
class NetworkMonitor(
    private val context: Context,
    private val onChanged: () -> Unit,
) {
    private val connectivity: ConnectivityManager? =
        context.getSystemService(ConnectivityManager::class.java)

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onChanged()
        override fun onLost(network: Network) = onChanged()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = onChanged()
        override fun onLinkPropertiesChanged(network: Network, props: LinkProperties) = onChanged()
    }

    fun start() {
        try {
            connectivity?.registerDefaultNetworkCallback(callback)
        } catch (_: Exception) {
            // The periodic controller tick still re-reads the interfaces.
        }
    }

    fun stop() {
        try {
            connectivity?.unregisterNetworkCallback(callback)
        } catch (_: Exception) {
            // Already unregistered.
        }
    }

    @Suppress("DEPRECATION")
    fun detect(): DetectedNetwork {
        val interfaces = mutableListOf<InterfaceInfo>()
        try {
            val enumeration = NetworkInterface.getNetworkInterfaces()
            while (enumeration != null && enumeration.hasMoreElements()) {
                val nif = enumeration.nextElement() ?: continue
                val up = try {
                    nif.isUp
                } catch (_: Exception) {
                    false
                }
                val addresses = try {
                    nif.inetAddresses.toList().filterIsInstance<Inet4Address>()
                } catch (_: Exception) {
                    emptyList()
                }
                interfaces += InterfaceInfo(nif.name.orEmpty(), up, addresses)
            }
        } catch (_: Exception) {
            // Fall through with whatever was collected.
        }

        val vpnAddresses = mutableListOf<Inet4Address>()
        try {
            val cm = connectivity
            if (cm != null) {
                for (network in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(network) ?: continue
                    if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                    val props = cm.getLinkProperties(network) ?: continue
                    for (linkAddress in props.linkAddresses) {
                        (linkAddress.address as? Inet4Address)?.let(vpnAddresses::add)
                    }
                }
            }
        } catch (_: Exception) {
            // Interface enumeration alone is enough for the common tun0 case.
        }

        return NetworkAddresses.detect(interfaces, vpnAddresses)
    }
}
