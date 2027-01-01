// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.agents

import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.protocol.agent.AgentMessage
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalRequest
import com.xblackbytesx.slopbuddy.protocol.hermes.HermesMessage
import com.xblackbytesx.slopbuddy.protocol.hermes.toAgent
import com.xblackbytesx.slopbuddy.protocol.agent.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnsTest {

    private fun messages(json: String): List<AgentMessage> = Wire.json.decodeFromString<List<HermesMessage>>(json).map { it.toAgent() }

    @Test fun `a saved turn folds tool calls into one steps group with results`() {
        val items = Transcript.build(messages("""[
            {"id":1,"role":"user","content":"What's in the folder?"},
            {"id":2,"role":"assistant","content":"","tool_calls":[{"id":"c1","type":"function","function":{"name":"terminal","arguments":"{}"}}]},
            {"id":3,"role":"tool","tool_call_id":"c1","tool_name":"terminal","content":"a.txt b.txt"},
            {"id":4,"role":"assistant","content":"","reasoning":"Two files.","tool_calls":[{"id":"c2","type":"function","function":{"name":"read_file","arguments":"{}"}}]},
            {"id":5,"role":"tool","tool_call_id":"c2","tool_name":"read_file","content":"hello"},
            {"id":6,"role":"assistant","content":"Two files: **a.txt** and b.txt."},
            {"id":7,"role":"user","content":"Thanks"}
        ]"""))
        assertEquals(3, items.size)
        val you = items[0] as TranscriptItem.You
        assertEquals("What's in the folder?", you.text)
        val agent = items[1] as TranscriptItem.Agent
        val kinds = agent.parts.map { it::class.simpleName }
        assertEquals(listOf("Steps", "Thinking", "Steps", "Prose"), kinds)
        val first = agent.parts[0] as TurnPart.Steps
        assertEquals("a.txt b.txt", first.steps.single().result)
        assertEquals("Thanks", (items[2] as TranscriptItem.You).text)
    }

    @Test fun `system messages and empty user turns are not shown`() {
        val items = Transcript.build(messages("""[{"id":1,"role":"system","content":"You are"},{"id":2,"role":"user","content":"  "}]"""))
        assertTrue(items.isEmpty())
    }

    @Test fun `a sent photo becomes a chip, its server path never shown`() {
        val items = Transcript.build(messages("""[
            {"id":1,"role":"user","content":"Which plant is this?\n\n[Image attached at: /opt/data/cache/images/api_1.jpg]"},
            {"id":2,"role":"user","content":"What do you see in this image?\n\n[Image attached at: /a.jpg]\n[Image attached at: /b.jpg]"}
        ]"""))
        assertEquals(TranscriptItem.You("u:1", "Which plant is this?", photos = 1), items[0])
        assertEquals(2, (items[1] as TranscriptItem.You).photos)
        assertTrue(items.none { "/opt/data" in (it as TranscriptItem.You).text })
    }

    private fun live() = LiveTurn(runId = "run_1", sessionId = "s", yourText = "Clean up")

    private fun LiveTurn.feed(vararg events: RunEvent) = events.fold(this, LiveTurnReducer::reduce)

    @Test fun `deltas grow one paragraph and tools open a steps group`() {
        val t = live().feed(
            RunEvent.Delta(1, "Look"),
            RunEvent.Delta(2, "ing."),
            RunEvent.ToolStarted(3, "terminal", "ls", "c1"),
            RunEvent.ToolStarted(4, "web_search", "weather", "c2"),
            RunEvent.ToolCompleted(5, "terminal", 0.4, false, "a b", "c1"),
            RunEvent.Delta(6, "Done"),
        )
        assertEquals(Phase.WORKING, t.phase)
        assertEquals(6L, t.lastSeq)
        assertEquals("Looking.", (t.parts[0] as TurnPart.Prose).text)
        val steps = (t.parts[1] as TurnPart.Steps).steps
        assertEquals(listOf(Step.State.DONE, Step.State.RUNNING), steps.map { it.state })
        assertEquals("a b", steps[0].result)
        assertEquals("Done", (t.parts[2] as TurnPart.Prose).text)
    }

    @Test fun `tool completion without call ids matches the running step by name`() {
        val t = live().feed(RunEvent.ToolStarted(1, "terminal", "ls", null), RunEvent.ToolCompleted(2, "terminal", 1.0, true, null, null))
        assertEquals(Step.State.FAILED, (t.parts[0] as TurnPart.Steps).steps[0].state)
    }

    @Test fun `an approval makes the agent need you until it is answered`() {
        val request = ApprovalRequest("ap_1", "rm -rf ***", "Delete build output", listOf(ApprovalChoice.ONCE, ApprovalChoice.DENY))
        val waiting = live().feed(RunEvent.Delta(1, "Sure"), RunEvent.ApprovalRequested(2, request))
        assertEquals(Phase.NEEDS_YOU, waiting.phase)
        // Deltas during the wait (rare) do not hide the request.
        assertEquals(Phase.NEEDS_YOU, waiting.feed(RunEvent.Reasoning(3, "hm")).phase)
        val other = waiting.feed(RunEvent.ApprovalResolved(4, "ap_other"))
        assertEquals(request, other.approval)
        val answered = waiting.feed(RunEvent.ApprovalResolved(4, "ap_1"))
        assertNull(answered.approval)
        assertEquals(Phase.WORKING, answered.phase)
    }

    @Test fun `completion settles running steps and uses the output when nothing streamed`() {
        val t = live().feed(RunEvent.ToolStarted(1, "terminal", null, "c"), RunEvent.Completed(2, "All clean."))
        assertEquals(Phase.DONE, t.phase)
        assertFalse(t.isActive)
        assertEquals(Step.State.DONE, (t.parts[0] as TurnPart.Steps).steps[0].state)
        assertEquals("All clean.", (t.parts[1] as TurnPart.Prose).text)
    }

    @Test fun `completion does not repeat streamed prose`() {
        val t = live().feed(RunEvent.Delta(1, "All clean."), RunEvent.Completed(2, "All clean."))
        assertEquals(1, t.parts.size)
    }

    @Test fun `interim commentary already streamed is not doubled`() {
        val t = live().feed(RunEvent.Delta(1, "Checking"), RunEvent.Interim(2, "Checking", alreadyStreamed = true))
        assertEquals("Checking", (t.parts.single() as TurnPart.Prose).text)
        val u = live().feed(RunEvent.Delta(1, "First."), RunEvent.Interim(2, "Second.", alreadyStreamed = false))
        assertEquals("First.\n\nSecond.", (u.parts.single() as TurnPart.Prose).text)
    }

    @Test fun `failure and stop end the turn`() {
        assertEquals(Phase.FAILED, live().feed(RunEvent.Failed(1, "boom")).phase)
        assertEquals("boom", live().feed(RunEvent.Failed(1, "boom")).error)
        assertEquals(Phase.STOPPED, live().feed(RunEvent.Status(1, stopping = true), RunEvent.Cancelled(2)).phase)
    }

    @Test fun `a final text replaces what the run said, never its steps or an earlier run`() {
        val asked = ApprovalRequest("ap", null, null, listOf(ApprovalChoice.TASK))
        val first = live().feed(RunEvent.Delta(1, "I'll do it."), RunEvent.ToolStarted(2, "mail", "a", "c1"), RunEvent.ApprovalRequested(3, asked))
        val second = first.feed(RunEvent.ContinuedIn(null, "run_2"))
        assertEquals("run_2" to null, second.runId to second.lastSeq)
        assertEquals(Phase.WORKING to null, second.phase to second.approval)
        val done = second.feed(
            RunEvent.ToolStarted(0, "mail", "a", "c1"), RunEvent.ToolCompleted(1, "mail", null, false, "sent", "c1"),
            RunEvent.Delta(2, "Se"), RunEvent.FinalText(3, "Sent."), RunEvent.Completed(4, null),
        )
        assertEquals(listOf("I'll do it.", "Sent."), done.parts.filterIsInstance<TurnPart.Prose>().map { it.text })
        assertEquals(1, done.parts.filterIsInstance<TurnPart.Steps>().single().steps.size)
        assertEquals(done.parts.size, done.parts.map { it.key }.distinct().size)
        // Hearing it twice, from the answer and from the server, changes nothing.
        assertEquals(second, second.feed(RunEvent.ContinuedIn(null, "run_2")))
    }

    @Test fun `text that was thinking after all folds away`() {
        val t = live().feed(RunEvent.Delta(1, "Let me see"), RunEvent.TextWasThinking(2), RunEvent.Delta(3, "Yes."))
        assertEquals(listOf("Let me see"), t.parts.filterIsInstance<TurnPart.Thinking>().map { it.text })
        assertEquals(listOf("Yes."), t.parts.filterIsInstance<TurnPart.Prose>().map { it.text })
    }

    @Test fun `truncated replay is remembered`() {
        assertTrue(live().feed(RunEvent.ReplayTruncated(null)).truncated)
    }
}
