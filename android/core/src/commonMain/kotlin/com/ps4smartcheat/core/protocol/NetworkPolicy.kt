package com.ps4smartcheat.core.protocol

import com.ps4smartcheat.platform.InetAddress

/** Local-network-only policy: ps4debug has no authentication and must never be used across the internet. */
object NetworkPolicy {
    fun isLocal(address: InetAddress): Boolean =
        address.isSiteLocal || address.isLinkLocal || address.isLoopback || if (address.isIPv4) isCgnat(address) else isUniqueLocal(address)

    /** 100.64.0.0/10 */
    private fun isCgnat(a: InetAddress): Boolean = (a.address[0].toInt() and 0xFF) == 100 && (a.address[1].toInt() and 0xC0) == 64

    /** fc00::/7 */
    private fun isUniqueLocal(a: InetAddress): Boolean = (a.address[0].toInt() and 0xFE) == 0xFC

    /** Validates a user-supplied host string without resolving DNS names (DNS is resolved at connect time). */
    fun validateHostSyntax(host: String): String? {
        val h = host.trim()
        if (h.isEmpty()) return "Enter the PS4 IP address"
        if (h.length > 253) return "Host name is too long"
        if (h.any { it.isWhitespace() }) return "Host must not contain spaces"
        return null
    }

    fun validatePort(port: Int): String? = if (port in 1..65535) null else "Port must be between 1 and 65535"
}
