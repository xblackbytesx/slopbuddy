// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.notify

import com.xblackbytesx.slopbuddy.agents.LiveRun
import com.xblackbytesx.slopbuddy.agents.LiveTurn
import com.xblackbytesx.slopbuddy.agents.Phase
import com.xblackbytesx.slopbuddy.chats.Reply
import com.xblackbytesx.slopbuddy.chats.ReplyPhase
import com.xblackbytesx.slopbuddy.protocol.hermes.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.hermes.ApprovalRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifyRulesTest {
    private val ask = ApprovalRequest("ap_1", "rm -rf ~/Downloads/*.dmg", "Delete installers", listOf(ApprovalChoice.ONCE, ApprovalChoice.DENY))

    private fun run(phase: Phase, approval: ApprovalRequest? = null, session: String = "s1") =
        LiveRun("a1", session, LiveTurn("run_1", session, "Tidy up Downloads", approval = approval, phase = phase))

    @Test fun anApprovalIsToldOnceWhileAway() {
        val rules = NotifyRules()
        assertTrue(rules.step(listOf(run(Phase.WORKING)), emptyMap(), foreground = false).isEmpty())
        val first = rules.step(listOf(run(Phase.NEEDS_YOU, ask)), emptyMap(), foreground = false)
        assertEquals(1, first.filterIsInstance<Effect.NeedsYou>().size)
        assertTrue(rules.step(listOf(run(Phase.NEEDS_YOU, ask)), emptyMap(), foreground = false).isEmpty())
    }

    @Test fun anApprovalWaitingWhenYouLeaveIsToldThen() {
        val rules = NotifyRules()
        assertTrue(rules.step(listOf(run(Phase.NEEDS_YOU, ask)), emptyMap(), foreground = true).isEmpty())
        val left = rules.step(listOf(run(Phase.NEEDS_YOU, ask)), emptyMap(), foreground = false)
        assertEquals(listOf(Effect.NeedsYou::class), left.map { it::class })
    }

    @Test fun aNewQuestionIsToldAgainAndAnAnswerClearsIt() {
        val rules = NotifyRules()
        rules.step(listOf(run(Phase.NEEDS_YOU, ask)), emptyMap(), false)
        val second = rules.step(listOf(run(Phase.NEEDS_YOU, ask.copy(requestId = "ap_2"))), emptyMap(), false)
        assertEquals(1, second.filterIsInstance<Effect.NeedsYou>().size)
        val answered = rules.step(listOf(run(Phase.WORKING)), emptyMap(), false)
        assertEquals(listOf(Effect.ClearNeedsYou("a1/s1")), answered)
    }

    @Test fun finishingAwayIsToldButNotWhileLooking() {
        val away = NotifyRules()
        away.step(listOf(run(Phase.WORKING)), emptyMap(), false)
        assertEquals(1, away.step(listOf(run(Phase.DONE)), emptyMap(), false).filterIsInstance<Effect.Finished>().size)

        val looking = NotifyRules()
        looking.step(listOf(run(Phase.WORKING)), emptyMap(), true)
        assertTrue(looking.step(listOf(run(Phase.DONE)), emptyMap(), true).isEmpty())
    }

    @Test fun aRunFirstSeenFinishedIsNotTold() {
        // Finished runs linger until their session reloads; seeing one later is not news.
        assertTrue(NotifyRules().step(listOf(run(Phase.DONE)), emptyMap(), false).isEmpty())
    }

    @Test fun aRunThatDisappearsClearsItsQuestion() {
        val rules = NotifyRules()
        rules.step(listOf(run(Phase.NEEDS_YOU, ask)), emptyMap(), false)
        assertEquals(listOf(Effect.ClearNeedsYou("a1/s1")), rules.step(emptyList(), emptyMap(), false))
    }

    @Test fun chatAnswersAreToldWhenDoneOrFailedButNotWhenStopped() {
        val rules = NotifyRules()
        rules.step(emptyList(), mapOf("c1" to Reply("c1"), "c2" to Reply("c2"), "c3" to Reply("c3")), false)
        val effects = rules.step(
            emptyList(),
            mapOf(
                "c1" to Reply("c1", "Hi", phase = ReplyPhase.DONE, savedId = 1),
                "c2" to Reply("c2", "", phase = ReplyPhase.FAILED, error = "x"),
                "c3" to Reply("c3", "Hi", phase = ReplyPhase.STOPPED, savedId = 2),
            ),
            false,
        )
        assertEquals(setOf("c1", "c2"), effects.filterIsInstance<Effect.Answered>().map { it.chatId }.toSet())
    }

    @Test fun busyCountsActiveRunsAndWritingChats() {
        val busy = NotifyRules.busy(
            listOf(run(Phase.WORKING), run(Phase.NEEDS_YOU, ask, "s2"), run(Phase.DONE, session = "s3")),
            mapOf("c1" to Reply("c1"), "c2" to Reply("c2", phase = ReplyPhase.DONE)),
        )
        assertEquals(listOf("a1"), busy.agentIds)
        assertEquals(1, busy.chats)
        assertTrue(busy.any)
    }
}
