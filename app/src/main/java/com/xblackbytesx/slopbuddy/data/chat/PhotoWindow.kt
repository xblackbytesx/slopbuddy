// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.data.chat

import com.xblackbytesx.slopbuddy.protocol.openai.ChatMessage

/**
 * Which photos a chat still sends (decision 38). A chat server keeps
 * nothing, so every request carries the whole conversation; sending every
 * photo every time would fill the model's context and slow each answer.
 * A photo goes with the message it came in and with your next [FOLLOWING]
 * messages. After that the model gets [note] in its place, and keeps what
 * it said about the photo in its own answers.
 *
 * One rule for both sides: what is sent, and the "No longer sent" label
 * on screen, so the two never disagree.
 */
object PhotoWindow {
    const val FOLLOWING = 2

    /**
     * Ids of your messages whose photos go with the request made from
     * [messages] (oldest first; the last message of yours is the one being
     * answered). Before you send again, the same set says what the model saw
     * last: a photo outside it is shown as no longer sent.
     */
    fun attached(messages: List<MessageRow>): Set<Long> {
        val yours = messages.filter { it.role == ChatMessage.USER }
        return yours.takeLast(FOLLOWING + 1).map { it.id }.toSet()
    }

    /** What the model reads where photos it no longer gets used to be. */
    fun note(count: Int): String =
        if (count == 1) "[The user sent a photo here earlier; it is no longer attached]"
        else "[The user sent $count photos here earlier; they are no longer attached]"
}
