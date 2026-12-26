package com.beamdeck.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections

data class LanNetworkInfo(
    val ipAddress: String,
    val interfaceName: String,
    val linkType: String, // "Ethernet", "Wi-Fi", or "Network"
    val linkSpeedMbps: Int?, // Wi-Fi link speed when available
    val broadcastAddresses: List<InetAddress>
)

object LanNetworkUtil {

    fun getLocalNetworkInfo(context: Context): LanNetworkInfo {
        var bestIp = "0.0.0.0"
        var bestIface = ""
        var bestPriority = -1
        val broadcasts = LinkedHashSet<InetAddress>()

        try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name.lowercase()
                // Skip cellular, VPN, loopback, dummy interfaces
                if (name.startsWith("tun") || name.startsWith("tap") ||
                    name.startsWith("ppp") || name.startsWith("rmnet") ||
                    name.startsWith("ccmni") || name.startsWith("dummy")
                ) {
                    continue
                }
                val priority = when {
                    name.startsWith("eth") -> 4
                    name.startsWith("wlan") -> 3
                    name.startsWith("swlan") || name.startsWith("ap") || name.startsWith("softap") -> 2
                    name.startsWith("rndis") -> 1
                    else -> 0
                }
                for (ifaceAddr in nif.interfaceAddresses) {
                    val addr = ifaceAddr.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        ifaceAddr.broadcast?.let { broadcasts.add(it) }
                        if (priority > bestPriority) {
                            bestPriority = priority
                            bestIp = addr.hostAddress ?: "0.0.0.0"
                            bestIface = nif.name
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Fallback below
        }

        // Always include universal LAN broadcast as fallback
        runCatching { broadcasts.add(InetAddress.getByName("255.255.255.255")) }

        val linkType = detectLinkType(context, bestIface)
        val linkSpeed = detectWifiSpeedMbps(context, linkType)

        return LanNetworkInfo(
            ipAddress = bestIp,
            interfaceName = bestIface.ifEmpty { "none" },
            linkType = linkType,
            linkSpeedMbps = linkSpeed,
            broadcastAddresses = broadcasts.toList()
        )
    }

    private fun detectLinkType(context: Context, ifaceName: String): String {
        val lower = ifaceName.lowercase()
        if (lower.startsWith("eth")) return "Ethernet"
        if (lower.startsWith("wlan")) return "Wi-Fi"

        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && cm != null) {
                val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                when {
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
                    else -> "Local Network"
                }
            } else {
                "Local Network"
            }
        } catch (_: Throwable) {
            "Local Network"
        }
    }

    @Suppress("DEPRECATION")
    private fun detectWifiSpeedMbps(context: Context, linkType: String): Int? {
        if (linkType != "Wi-Fi") return null
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val speed = wm?.connectionInfo?.linkSpeed ?: -1
            if (speed > 0) speed else null
        } catch (_: Throwable) {
            null
        }
    }
}
