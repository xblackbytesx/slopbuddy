// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.chats

import com.xblackbytesx.slopbuddy.data.ServerKind
import com.xblackbytesx.slopbuddy.data.chat.ChatRow
import com.xblackbytesx.slopbuddy.data.chat.ChatStore
import com.xblackbytesx.slopbuddy.data.chat.MessageRow
import com.xblackbytesx.slopbuddy.protocol.openai.ConvergeInfo
import com.xblackbytesx.slopbuddy.protocol.openai.ModelEntry
import com.xblackbytesx.slopbuddy.ui.chats.contextShare
import com.xblackbytesx.slopbuddy.ui.chats.displayName
import com.xblackbytesx.slopbuddy.ui.chats.ordered
import com.xblackbytesx.slopbuddy.ui.chats.shortTokens
import com.xblackbytesx.slopbuddy.ui.chats.showLive
import com.xblackbytesx.slopbuddy.ui.chats.snippet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatWordsTest {
    @Test fun titlesFromTheModelAreTidied() {
        assertEquals("Weekend trains to Ghent", ChatHub.cleanTitle("<think>hmm</think>\"Weekend trains to Ghent.\""))
        assertEquals("Ghent trip", ChatHub.cleanTitle("Title: **Ghent trip**\nBecause you asked about it"))
        assertEquals("Ghent trip", ChatHub.cleanTitle("\n\n  “Ghent trip”  "))
        assertNull(ChatHub.cleanTitle("<think>never finished"))
        assertNull(ChatHub.cleanTitle("\"\""))
        val long = ChatHub.cleanTitle("a".repeat(80))!!
        assertEquals(60, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test fun provisionalTitleIsTheFirstLineCutAtAWord() {
        assertEquals("Cheapest way to Ghent?", ChatStore.provisionalTitle("\n  Cheapest way to Ghent?\nWe are two."))
        assertEquals("New chat", ChatStore.provisionalTitle("   "))
        val t = ChatStore.provisionalTitle("I would like to plan a long weekend in Ghent with the kids, trains only please")
        assertEquals("I would like to plan a long weekend in Ghent with the kids…", t)
    }

    @Test fun likeWildcardsAreEscaped() {
        assertEquals("50\\% off\\_now \\\\o/", ChatStore.likeEscape("50% off_now \\o/"))
    }

    @Test fun tokensReadShort() {
        assertEquals("32K", shortTokens(32768))
        assertEquals("128K", shortTokens(131072))
        assertEquals("1M", shortTokens(1_048_576))
        assertEquals("1.5K", shortTokens(1536))
        assertEquals("900", shortTokens(900))
    }

    @Test fun meterNeedsBothNumbers() {
        val chat = ChatRow("c", "s", "m", null, "t", false, 0, 0, usedTokens = 52000, contextLength = 131072)
        assertEquals(0.3967f, contextShare(chat)!!, 0.001f)
        assertNull(contextShare(chat.copy(usedTokens = null)))
        assertNull(contextShare(chat.copy(contextLength = null)))
        assertNull(contextShare(chat.copy(contextLength = 0)))
    }

    @Test fun personasFirstOnConvergeByTitle() {
        val models = listOf(
            ModelEntry("zeta", "converge", 8192, ConvergeInfo("model", null, null)),
            ModelEntry("trip", "persona", 131072, ConvergeInfo("persona", "Trip planner", "Trains")),
            ModelEntry("alpha", "converge", null, null),
            ModelEntry("chef", "persona", null, ConvergeInfo("persona", "Sous-chef", null)),
        )
        assertEquals(listOf("chef", "trip", "alpha", "zeta"), ordered(models, ServerKind.CONVERGE).map { it.id })
        assertEquals(listOf("alpha", "chef", "trip", "zeta"), ordered(models, ServerKind.OPENAI).map { it.id })
        assertEquals("Trip planner", displayName(models[1], ServerKind.CONVERGE))
        assertEquals("trip", displayName(models[1], ServerKind.OPENAI))
        assertEquals("qwen3-30b", displayName("local/qwen3-30b", null))
    }

    @Test fun liveReplyGivesWayToItsSavedCopy() {
        val saved = MessageRow(id = 7, chatId = "c", role = "assistant", content = "Hi", createdAt = 0)
        assertFalse(showLive(null, emptyList()))
        assertTrue(showLive(Reply("c", "H"), emptyList()))
        assertTrue(showLive(Reply("c", "Hi", phase = ReplyPhase.DONE, savedId = 7), emptyList()))
        assertFalse(showLive(Reply("c", "Hi", phase = ReplyPhase.DONE, savedId = 7), listOf(saved)))
        // A failure with nothing to save stays on screen.
        assertTrue(showLive(Reply("c", "", phase = ReplyPhase.FAILED, error = "x"), listOf(saved)))
    }

    @Test fun searchSnippetCentersTheMatch() {
        val text = "Well, the cheapest trains to Ghent are usually about three weeks ahead, and the Saturday ones fill up first."
        val s = snippet(text, "three weeks")!!
        assertTrue(s, s.startsWith("…") && "three weeks" in s)
        assertEquals("Short one", snippet("Short\n one", "one"))
        assertNull(snippet(null, "x"))
    }
}
