// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol

import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8

/** One server-sent event. Comments (`: keepalive`) are not events. */
data class SseEvent(val id: String?, val event: String?, val data: String)

/**
 * Incremental SSE reader per the HTML spec: `data:` lines join with `\n`,
 * a blank line dispatches, `id:` and `event:` apply to the event being
 * built, lines starting with `:` are comments. Handles CRLF, LF and CR.
 * Memory is bounded by [maxEventBytes]; a larger event is a protocol error,
 * found while it arrives and not only at its end.
 */
class SseReader(private val source: BufferedSource, private val maxEventBytes: Int = 4 * 1024 * 1024) {
    private var id: String? = null
    private var event: String? = null
    private val data = StringBuilder()
    private var hasData = false

    /** The next event, or null at the end of the stream. */
    fun next(): SseEvent? {
        while (true) {
            val line = readLine() ?: return null
            if (line.isEmpty()) {
                if (hasData) {
                    val out = SseEvent(id, event, data.toString())
                    data.setLength(0)
                    hasData = false
                    event = null
                    return out
                }
                event = null
                continue
            }
            if (line[0] == ':') continue
            val colon = line.indexOf(':')
            val field = if (colon < 0) line else line.substring(0, colon)
            var value = if (colon < 0) "" else line.substring(colon + 1)
            if (value.startsWith(' ')) value = value.substring(1)
            when (field) {
                "data" -> {
                    if (hasData) data.append('\n')
                    data.append(value)
                    hasData = true
                    if (data.length > maxEventBytes) throw WireError.Protocol("event larger than $maxEventBytes bytes")
                }
                "event" -> event = value
                "id" -> if ('\u0000' !in value) id = value
                else -> Unit // "retry" and unknown fields: ignored.
            }
        }
    }

    private fun readLine(): String? {
        if (source.exhausted()) return null
        var searched = 0L
        var idx: Long
        while (true) {
            idx = source.buffer.indexOfElement(NEWLINES, searched)
            if (idx != -1L) break
            searched = source.buffer.size
            checkLength(searched)
            if (!source.request(searched + 1)) return source.readUtf8()
        }
        checkLength(idx)
        val line = source.readUtf8(idx)
        val terminator = source.readByte()
        if (terminator == CR && source.request(1) && source.buffer[0] == LF) source.skip(1)
        return line
    }

    private fun checkLength(length: Long) {
        if (length > maxEventBytes) throw WireError.Protocol("line longer than $maxEventBytes bytes")
    }

    private companion object {
        val NEWLINES = "\r\n".encodeUtf8()
        const val CR = '\r'.code.toByte()
        const val LF = '\n'.code.toByte()
    }
}
