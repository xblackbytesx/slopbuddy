// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.openai

/** An answer split into its reasoning (if any) and what is meant for you. */
data class Split(val thinking: String?, val answer: String)

/**
 * Some models (Qwen, DeepSeek R1 through llama.cpp without a reasoning
 * parser) write their reasoning inline as `<think>...</think>` before the
 * answer. This moves it aside so it folds like reasoning sent separately.
 * Works on partial text while streaming: an open `<think>` with no close
 * yet is all thinking, and a half-written `<thi` at the very start is held
 * back rather than flashed as answer text.
 */
object ThinkTags {
    private const val OPEN = "<think>"
    private const val CLOSE = "</think>"

    fun split(text: String): Split {
        val lead = text.length - text.trimStart().length
        val body = text.substring(lead)
        if (body.isEmpty()) return Split(null, "")
        if (!body.startsWith(OPEN)) {
            // Possibly the start of "<think>" still arriving.
            return if (OPEN.startsWith(body)) Split(null, "") else Split(null, text)
        }
        val end = body.indexOf(CLOSE)
        if (end < 0) return Split(body.substring(OPEN.length).trim().ifEmpty { null }, "")
        val thinking = body.substring(OPEN.length, end).trim().ifEmpty { null }
        return Split(thinking, body.substring(end + CLOSE.length).trimStart())
    }
}
