// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol

import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SseReaderTest {

    private fun read(text: String): List<SseEvent> {
        val reader = SseReader(Buffer().writeUtf8(text))
        return generateSequence { reader.next() }.toList()
    }

    @Test fun `id, event and data are read and comments skipped`() {
        val events = read(": open\n\nid: 3\nevent: x\ndata: {\"a\":1}\n\n: keepalive\n\nid: 4\ndata: b\n\n")
        assertEquals(listOf(SseEvent("3", "x", "{\"a\":1}"), SseEvent("4", null, "b")), events)
    }

    @Test fun `multi-line data joins with newlines`() {
        assertEquals("one\ntwo", read("data: one\ndata: two\n\n").single().data)
    }

    @Test fun `CRLF and CR terminators work`() {
        assertEquals(listOf("a", "b"), read("data: a\r\n\r\ndata: b\r\r").map { it.data })
    }

    @Test fun `multi-byte characters survive`() {
        assertEquals("Sir SlopALot ⚔️ café", read("data: Sir SlopALot ⚔️ café\n\n").single().data)
    }

    @Test fun `an event without the closing blank line is not dispatched`() {
        val reader = SseReader(Buffer().writeUtf8("data: half"))
        assertNull(reader.next())
    }

    @Test fun `the last id carries over to later events`() {
        val events = read("id: 7\ndata: a\n\ndata: b\n\n")
        assertEquals(listOf("7", "7"), events.map { it.id })
    }

    @Test(expected = WireError.Protocol::class)
    fun `an oversized event is a protocol error`() {
        SseReader(Buffer().writeUtf8("data: " + "x".repeat(100) + "\n\n"), maxEventBytes = 50).next()
    }
}
