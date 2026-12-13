// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Which server addresses SlopBuddy talks to (decision 9).
 *
 * https always. Plain http only for a local or VPN address: loopback,
 * RFC 1918, link-local, 100.64.0.0/10 (NetBird, Tailscale), IPv6 ULA and
 * link-local, and the `.local`, `.lan`, `.home.arpa`, `.internal` names.
 * The name check runs when an address is typed; [isLocalAddress] runs again
 * on the socket actually connected ([CleartextGuard]), so a name that
 * resolves somewhere public never carries a key in the clear.
 */
object AddressPolicy {

    sealed interface Result {
        data class Ok(val url: HttpUrl, val cleartext: Boolean) : Result
        data class Rejected(val reason: Reason) : Result
    }

    enum class Reason { EMPTY, MALFORMED, CLEARTEXT_PUBLIC, CREDENTIALS_IN_URL, QUERY_OR_FRAGMENT }

    private val localSuffixes = listOf(".local", ".lan", ".home.arpa", ".internal")

    /** Parses what a person typed. No scheme means https. */
    fun parse(input: String): Result {
        val trimmed = input.trim().trimEnd('/')
        if (trimmed.isEmpty()) return Result.Rejected(Reason.EMPTY)
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val scheme = withScheme.substringBefore("://").lowercase()
        if (scheme != "http" && scheme != "https") return Result.Rejected(Reason.MALFORMED)
        val url = withScheme.toHttpUrlOrNull() ?: return Result.Rejected(Reason.MALFORMED)
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) {
            return Result.Rejected(Reason.CREDENTIALS_IN_URL)
        }
        if (url.query != null || url.fragment != null) return Result.Rejected(Reason.QUERY_OR_FRAGMENT)
        if (!url.isHttps && !isLocalHost(url.host)) return Result.Rejected(Reason.CLEARTEXT_PUBLIC)
        // Normalized: no trailing slash, so paths append cleanly.
        val normalized = url.newBuilder().encodedPath(url.encodedPath.trimEnd('/').ifEmpty { "/" }).build()
        return Result.Ok(normalized, cleartext = !url.isHttps)
    }

    /** A host name or literal that may be reached over plain http. */
    fun isLocalHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (h == "localhost") return true
        if (localSuffixes.any { h.endsWith(it) }) return true
        val literal = parseLiteral(h) ?: return false
        return isLocalAddress(literal)
    }

    fun isLocalAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) return true
        val b = address.address
        return when (address) {
            // 100.64.0.0/10, the shared range NetBird and Tailscale hand out.
            is Inet4Address -> (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64
            // fc00::/7, unique local addresses.
            is Inet6Address -> (b[0].toInt() and 0xfe) == 0xfc
            else -> false
        }
    }

    /** IPv4 or IPv6 literal only; never resolves a name. */
    private fun parseLiteral(host: String): InetAddress? {
        val bare = host.removePrefix("[").removeSuffix("]")
        val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(bare)
        if (ipv4 != null) {
            val parts = ipv4.groupValues.drop(1).map { it.toInt() }
            if (parts.any { it > 255 }) return null
            return InetAddress.getByAddress(parts.map { it.toByte() }.toByteArray())
        }
        if (':' in bare && bare.all { it.isDigit() || it in 'a'..'f' || it == ':' || it == '.' || it == '%' }) {
            // A literal with a colon never triggers a DNS lookup.
            return runCatching { InetAddress.getByName(bare.substringBefore('%')) }.getOrNull()
        }
        return null
    }
}
