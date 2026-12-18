package com.example.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

enum class NetworkMode {
    HOTSPOT,
    WIFI,
    NONE
}

data class LocalNetworkInfo(
    val mode: NetworkMode = NetworkMode.NONE,
    val localIp: String? = null,
    val broadcastAddresses: List<InetAddress> = emptyList(),
    val interfaceLabel: String = "Offline"
)

object NetworkTopologyHelper {

    fun inspectLocalNetwork(context: Context): LocalNetworkInfo {
        val apEnabled = isWifiHotspotEnabled(context)
        val wifiConnected = isWifiTransportConnected(context)

        val candidates = mutableListOf<Triple<String, Inet4Address, InetAddress?>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isPointToPoint) continue
                val name = iface.name.lowercase()
                // Ignore cellular data interfaces (rmnet, ccmni, pdp, etc.)
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("pdp") || name.startsWith("tun")) {
                    continue
                }
                for (ifAddr in iface.interfaceAddresses) {
                    val addr = ifAddr.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        candidates.add(Triple(name, addr, ifAddr.broadcast))
                    }
                }
            }
        } catch (_: Exception) {
        }

        // Prioritize hotspot AP interfaces or wlan interfaces
        val sorted = candidates.sortedByDescending { (name, addr, _) ->
            val ip = addr.hostAddress ?: ""
            when {
                name.contains("ap") || name.contains("softap") || name.contains("swlan") -> 100
                ip.startsWith("192.168.43.") || ip.startsWith("192.168.49.") -> 90
                name.startsWith("wlan") -> 80
                else -> 50
            }
        }

        val primary = sorted.firstOrNull()
        val broadcasts = sorted.mapNotNull { it.third }.distinct().toMutableList()
        try {
            val globalBcast = InetAddress.getByName("255.255.255.255")
            if (!broadcasts.contains(globalBcast)) {
                broadcasts.add(globalBcast)
            }
        } catch (_: Exception) {
        }

        val detectedMode = when {
            apEnabled -> NetworkMode.HOTSPOT
            primary != null && (
                primary.first.contains("ap") ||
                    primary.first.contains("softap") ||
                    primary.first.contains("swlan") ||
                    primary.second.hostAddress?.startsWith("192.168.43.") == true ||
                    primary.second.hostAddress?.startsWith("192.168.49.") == true
                ) -> NetworkMode.HOTSPOT
            wifiConnected || primary != null -> NetworkMode.WIFI
            else -> NetworkMode.NONE
        }

        val label = when (detectedMode) {
            NetworkMode.HOTSPOT -> "Hotspot Zone (${primary?.first ?: "AP"})"
            NetworkMode.WIFI -> "Wi-Fi Zone (${primary?.first ?: "wlan"})"
            NetworkMode.NONE -> "No Wi-Fi or Hotspot"
        }

        return LocalNetworkInfo(
            mode = detectedMode,
            localIp = primary?.second?.hostAddress,
            broadcastAddresses = broadcasts,
            interfaceLabel = label
        )
    }

    private fun isWifiTransportConnected(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val active = cm.activeNetwork
            val caps = if (active != null) cm.getNetworkCapabilities(active) else null
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun isWifiHotspotEnabled(context: Context): Boolean {
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return false
            val method = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
            method.isAccessible = true
            (method.invoke(wifiManager) as? Boolean) == true
        } catch (_: Exception) {
            false
        }
    }
}
