// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.hermes

import com.xblackbytesx.slopbuddy.protocol.SseEvent
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.agent.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Payloads as hermes-agent's api_server_runs.py writes them (v1.0.0). */
class RunEventsTest {

    private fun parse(data: String, id: String? = null) = RunEvents.parse(SseEvent(id, null, data))

    @Test fun `deltas carry seq from the payload`() {
        val e = parse("""{"event":"message.delta","run_id":"run_1","timestamp":1.0,"delta":"Hel","seq":4}""")
        assertEquals(RunEvent.Delta(4, "Hel"), e)
    }

    @Test fun `seq falls back to the SSE id`() {
        assertEquals(9L, parse("""{"event":"message.delta","delta":"x"}""", id = "9")?.seq)
    }

    @Test fun `tool events use the runs field names`() {
        val started = parse("""{"event":"tool.started","run_id":"r","timestamp":1,"tool":"terminal","preview":"ls -la","tool_call_id":"c1","seq":1}""")
        assertEquals(RunEvent.ToolStarted(1, "terminal", "ls -la", "c1"), started)
        val done = parse("""{"event":"tool.completed","run_id":"r","timestamp":1,"tool":"terminal","duration":1.25,"error":true,"tool_call_id":"c1","preview":"denied","seq":2}""")
        assertEquals(RunEvent.ToolCompleted(2, "terminal", 1.25, failed = true, preview = "denied", callId = "c1"), done)
    }

    @Test fun `approval requests keep only known choices`() {
        val e = parse(
            """{"command":"rm -rf ***","description":"Delete files","request_id":"ap_1","event":"approval.request",
               "run_id":"r","timestamp":1,"choices":["once","session","always","deny","later"],"seq":5}""",
        ) as RunEvent.ApprovalRequested
        assertEquals("ap_1", e.request.requestId)
        assertEquals(listOf(ApprovalChoice.ONCE, ApprovalChoice.SESSION, ApprovalChoice.ALWAYS, ApprovalChoice.DENY), e.request.choices)
    }

    @Test fun `an approval without choices still offers once and deny`() {
        val e = parse("""{"event":"approval.request","seq":1}""") as RunEvent.ApprovalRequested
        assertEquals(listOf(ApprovalChoice.ONCE, ApprovalChoice.DENY), e.request.choices)
    }

    @Test fun `terminal events`() {
        assertEquals(RunEvent.Completed(9, "Done."), parse("""{"event":"run.completed","output":"Done.","seq":9}"""))
        assertEquals(RunEvent.Failed(3, "boom"), parse("""{"event":"run.failed","error":"boom","seq":3}"""))
        assertEquals(RunEvent.Cancelled(3), parse("""{"event":"run.interrupted","seq":3}"""))
    }

    @Test fun `unknown events and non-json frames do not break the stream`() {
        assertTrue(parse("""{"event":"subagent.start","goal":"x"}""") is RunEvent.Unknown)
        assertEquals(null, parse("not json"))
        assertEquals(null, parse("[1,2]"))
    }
}
