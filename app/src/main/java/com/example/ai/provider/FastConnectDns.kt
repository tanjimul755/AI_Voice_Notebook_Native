package com.example.ai.provider

import okhttp3.Dns
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Dual-stack DNS helper for OkHttp 4.x.
 *
 * Orders IPv4 ahead of IPv6 on mobile/dual-stack networks and remembers failed addresses/families
 * when a connection times out so subsequent calls immediately flip to a working address.
 */
object FastConnectDns : Dns {

    private const val PENALTY_TTL_MS = 30_000L

    private val lastSelectedAddress = ConcurrentHashMap<String, InetAddress>()
    private val failedAddresses = ConcurrentHashMap<String, MutableMap<InetAddress, Long>>()

    override fun lookup(hostname: String): List<InetAddress> {
        val systemAddresses = Dns.SYSTEM.lookup(hostname)
        if (systemAddresses.size <= 1 ||
            hostname.equals("localhost", ignoreCase = true) ||
            isIpLiteral(hostname) ||
            systemAddresses.any { it.isLoopbackAddress }
        ) {
            return systemAddresses
        }

        val now = System.currentTimeMillis()
        val hostFailures = failedAddresses[hostname]
        hostFailures?.entries?.removeIf { (now - it.value) >= PENALTY_TTL_MS }

        val healthyAddresses = if (!hostFailures.isNullOrEmpty()) {
            systemAddresses.filter { !hostFailures.containsKey(it) }.ifEmpty { systemAddresses }
        } else {
            systemAddresses
        }

        // Always prefer IPv4 ahead of IPv6 on mobile & emulator networks (IPv6 is frequently blackholed in NAT)
        val v4 = healthyAddresses.filterIsInstance<Inet4Address>()
        val v6 = healthyAddresses.filterIsInstance<Inet6Address>()
        val ordered = ArrayList<InetAddress>(systemAddresses.size)
        ordered.addAll(v4)
        ordered.addAll(v6)
        for (addr in systemAddresses) {
            if (!ordered.contains(addr)) ordered.add(addr)
        }

        ordered.firstOrNull()?.let { lastSelectedAddress[hostname] = it }
        return ordered
    }

    /**
     * Records a connect failure for the most recently tried address on [hostname] so the next
     * attempt rotates to another address without banning the entire IPv4 family.
     */
    fun markFailed(hostname: String?) {
        if (hostname.isNullOrBlank()) return
        val lastAddr = lastSelectedAddress[hostname] ?: return
        val map = failedAddresses.getOrPut(hostname) { ConcurrentHashMap() }
        map[lastAddr] = System.currentTimeMillis()
    }

    fun invalidate(hostname: String?) {
        markFailed(hostname)
    }

    fun clearCacheForTesting() {
        lastSelectedAddress.clear()
        failedAddresses.clear()
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true // IPv6 literal
        val parts = host.split('.')
        return parts.size == 4 && parts.all { part ->
            val n = part.toIntOrNull() ?: return@all false
            n in 0..255
        }
    }
}
