package com.agy.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.util.Log
import java.net.Inet4Address
import java.net.Inet6Address

/**
 * All visible DNS servers (active network first, then every other), IPv4
 * ordered before IPv6 and de-duplicated. Scoped IPv6 addresses are dropped.
 * Falls back to 1.1.1.1 / 8.8.8.8 / 8.8.4.4 when nothing is visible.
 */
object DnsCollector {
    private const val TAG = "DnsCollector"
    private val FALLBACK_DNS = arrayOf("8.8.8.8", "1.1.1.1", "8.8.4.4")

    @JvmStatic
    fun collectDnsServers(context: Context): List<String> {
        val ipv4 = ArrayList<String>()
        val ipv6 = ArrayList<String>()
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val active: Network? = cm.activeNetwork
                if (active != null) {
                    addDns(ipv4, ipv6, cm.getLinkProperties(active))
                }
                for (network in cm.allNetworks) {
                    addDns(ipv4, ipv6, cm.getLinkProperties(network))
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "ACCESS_NETWORK_STATE missing; using fallback DNS", e)
        } catch (e: Exception) {
            Log.w(TAG, "DNS discovery failed", e)
        }
        val servers = ArrayList<String>(ipv4.size + ipv6.size + FALLBACK_DNS.size)
        servers.addAll(ipv4)
        servers.addAll(ipv6)
        // Always guarantee public DNS fallbacks so DNS never fails on empty or loopback-only networks.
        for (fallback in FALLBACK_DNS) {
            if (!servers.contains(fallback)) {
                servers.add(fallback)
            }
        }
        return servers
    }

    private fun addDns(ipv4: MutableList<String>, ipv6: MutableList<String>, link: LinkProperties?) {
        if (link == null) return
        for (addr in link.dnsServers) {
            if (addr == null) continue
            val ip = addr.hostAddress ?: continue
            if (ip.isEmpty() || ip.indexOf('%') >= 0) continue
            // Android uses internal netd sockets for Private DNS and does NOT run a UDP DNS
            // listener on port 53; querying loopback yields "connection refused".
            if (addr.isLoopbackAddress || addr.isAnyLocalAddress || ip == "::1" || ip.startsWith("127.")) {
                continue
            }
            if (addr is Inet4Address) {
                if (!ipv4.contains(ip)) ipv4.add(ip)
            } else if (addr is Inet6Address) {
                if (!ipv6.contains(ip)) ipv6.add(ip)
            }
        }
    }
}
