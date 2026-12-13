// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol

import com.xblackbytesx.slopbuddy.protocol.AddressPolicy.Reason
import com.xblackbytesx.slopbuddy.protocol.AddressPolicy.Result
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AddressPolicyTest {

    private fun ok(input: String): Result.Ok = AddressPolicy.parse(input) as Result.Ok
    private fun rejected(input: String): Reason = (AddressPolicy.parse(input) as Result.Rejected).reason

    @Test fun `no scheme means https`() {
        val r = ok("hermes-api.example.org")
        assertEquals("https://hermes-api.example.org/", r.url.toString())
        assertFalse(r.cleartext)
    }

    @Test fun `trailing slashes and spaces are trimmed, paths kept`() {
        assertEquals("https://example.org/hermes", ok("  https://example.org/hermes/ ").url.toString())
    }

    @Test fun `plain http to a public name is refused`() {
        assertEquals(Reason.CLEARTEXT_PUBLIC, rejected("http://hermes.example.org"))
        assertEquals(Reason.CLEARTEXT_PUBLIC, rejected("http://8.8.8.8:8642"))
    }

    @Test fun `plain http to local and VPN addresses is allowed`() {
        for (host in listOf(
            "http://192.168.1.20:8642", "http://10.0.0.5", "http://172.16.4.1", "http://127.0.0.1:8642",
            "http://localhost:8642", "http://100.64.0.7", "http://100.127.255.1", "http://nas.local",
            "http://box.lan", "http://hermes.home.arpa", "http://[fd12:3456::1]:8642", "http://[fe80::1]",
        )) {
            assertTrue(host, ok(host).cleartext)
        }
    }

    @Test fun `100_128 is outside the CGNAT range`() {
        assertEquals(Reason.CLEARTEXT_PUBLIC, rejected("http://100.128.0.1"))
    }

    @Test fun `credentials, queries and odd schemes are refused`() {
        assertEquals(Reason.CREDENTIALS_IN_URL, rejected("https://me:secret@example.org"))
        assertEquals(Reason.QUERY_OR_FRAGMENT, rejected("https://example.org/?key=abc"))
        assertEquals(Reason.MALFORMED, rejected("ftp://example.org"))
        assertEquals(Reason.EMPTY, rejected("   "))
    }

    @Test fun `a local-looking name is not trusted by its address check`() {
        // Names are only judged by suffix; the socket check decides the rest.
        assertFalse(AddressPolicy.isLocalHost("local.example.org"))
        assertFalse(AddressPolicy.isLocalAddress(InetAddress.getByName("1.1.1.1")))
        assertTrue(AddressPolicy.isLocalAddress(InetAddress.getByName("192.168.0.1")))
    }
}
