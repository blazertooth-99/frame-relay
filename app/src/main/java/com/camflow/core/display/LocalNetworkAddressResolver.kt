package com.camflow.core.display

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Pure-JVM resolver for the active non-loopback local IPv4 address.
 * Prefers Wi-Fi / hotspot interfaces (`wlan*`, `ap*`, `swlan*`), falls back to any
 * site-local or non-loopback IPv4 address, and finally `"127.0.0.1"`.
 */
object LocalNetworkAddressResolver {

    private val PREFERRED_PREFIXES = listOf("wlan", "ap", "swlan")

    fun resolveLocalIpv4(): String {
        val interfaces = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        }.getOrDefault(emptyList())

        var preferredCandidate: String? = null
        var siteLocalCandidate: String? = null
        var fallbackCandidate: String? = null

        for (iface in interfaces) {
            val isActive = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
            if (!isActive) continue

            val nameLower = iface.name.orEmpty().lowercase()
            val isPreferred = PREFERRED_PREFIXES.any { prefix -> nameLower.startsWith(prefix) }

            val addresses = runCatching {
                iface.inetAddresses?.toList().orEmpty()
            }.getOrDefault(emptyList())

            for (addr in addresses) {
                if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                val host = addr.hostAddress?.takeIf { it.isNotBlank() } ?: continue

                if (isPreferred && addr.isSiteLocalAddress) {
                    return host
                }
                if (isPreferred && preferredCandidate == null) {
                    preferredCandidate = host
                } else if (addr.isSiteLocalAddress && siteLocalCandidate == null) {
                    siteLocalCandidate = host
                } else if (fallbackCandidate == null) {
                    fallbackCandidate = host
                }
            }
        }

        return preferredCandidate ?: siteLocalCandidate ?: fallbackCandidate ?: "127.0.0.1"
    }
}
