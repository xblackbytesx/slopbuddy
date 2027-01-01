// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.hermes

import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.agent.AgentMessage
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalRequest
import com.xblackbytesx.slopbuddy.protocol.agent.ProviderModels
import com.xblackbytesx.slopbuddy.protocol.agent.RunEvent
import com.xblackbytesx.slopbuddy.protocol.agent.RunModel
import com.xblackbytesx.slopbuddy.protocol.agent.RunRef
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** What Hermes's answers and errors become behind the shared agent interface (decision 43). */
class HermesAgentTest {
    private val server = MockWebServer()
    private val run = RunRef("s1", "run_1")
    private val request = ApprovalRequest("ap_1", null, null, listOf(ApprovalChoice.ONCE, ApprovalChoice.DENY))

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun agent() = HermesAgent(HermesClient(HermesEndpoint(server.url("/"), "k"), Wire.baseClient()))
    private fun answer(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    @Test fun `what already happened is not an error, anything else is`() = runBlocking {
        answer("""{"error":{"message":"x","code":"approval_not_pending"}}""", 409)
        agent().answer(run, request, ApprovalChoice.DENY)
        assertEquals("""{"choice":"deny","request_id":"ap_1"}""", server.takeRequest().body!!.utf8())
        answer("""{"error":{"message":"x","code":"run_not_active"}}""", 409)
        agent().stop(run)

        answer("""{"error":{"message":"x","code":"run_not_active"}}""", 409)
        try { agent().answer(run, request, ApprovalChoice.ONCE); fail() } catch (e: WireError.Server) { assertEquals("run_not_active", e.code) }
        answer("""{"error":{"message":"busy"}}""", 503)
        try { agent().stop(run); fail() } catch (e: WireError.Server) { assertEquals(503, e.status) }
    }

    @Test fun `a lost answer to a send is asked for again with the same key`() = runBlocking {
        server.enqueue(MockResponse.Builder().onRequestStart(SocketEffect.CloseSocket()).build())
        answer("""{"run_id":"run_1","status":"started"}""", 202)
        assertEquals("run_1", agent().startRun("s1", "Hi", null, emptyList()))
        // Every request that reached the server carried one and the same key.
        val keys = generateSequence { server.takeRequest(100, TimeUnit.MILLISECONDS) }.map { it.headers["Idempotency-Key"] }.toList()
        assertEquals(1, keys.filterNotNull().distinct().size)
    }

    @Test fun `every approval choice keeps Hermes's name`() {
        val offered = ApprovalChoice.entries - ApprovalChoice.TASK
        assertEquals(listOf("once", "session", "always", "deny"), offered.map { it.wire })
        offered.forEach { assertEquals(it, approvalChoiceOf(it.wire)) }
    }

    @Test fun `a run's status becomes its ending, or null while it goes`() = runBlocking {
        suspend fun outcome(json: String): RunEvent? { answer(json); return agent().outcome(run) }
        assertNull(outcome("""{"run_id":"run_1","status":"running"}"""))
        assertEquals(RunEvent.Completed(null, "Done."), outcome("""{"status":"completed","output":"Done."}"""))
        assertEquals(RunEvent.Failed(null, "boom"), outcome("""{"status":"failed","error":"boom"}"""))
        assertEquals(RunEvent.Cancelled(null), outcome("""{"status":"interrupted"}"""))
    }

    @Test fun `no scheduler is null, a failing one is an error`() = runBlocking {
        answer("""{"error":"Cron module not available"}""", 501)
        assertNull(agent().jobs())
        answer("""{"error":"no such route"}""", 404)
        assertNull(agent().jobs())
        answer("""{"jobs":[]}""")
        assertTrue(agent().jobs()!!.isEmpty())
        answer("""{"error":"boom"}""", 500)
        try { agent().jobs(); fail() } catch (e: WireError.Server) { assertEquals(500, e.status) }
    }

    @Test fun `sessions say where they came from and which to hide`() = runBlocking {
        answer("""{"data":[
            {"id":"a","source":"api_server","started_at":5.0,"pinned":true},
            {"id":"b","source":"telegram","started_at":5.0,"last_active":9.0},
            {"id":"c","archived":true},{"id":"d","is_internal_child":true}],"has_more":true}""")
        val page = agent().sessions()
        assertTrue(page.hasMore)
        assertEquals(listOf(null, "telegram", null, null), page.sessions.map { it.via })
        assertEquals(listOf(5.0, 9.0, null, null), page.sessions.map { it.lastActive })
        assertEquals(listOf(false, false, true, true), page.sessions.map { it.hidden })
        assertEquals(listOf(true, false, false, false), page.sessions.map { it.pinned })
    }

    @Test fun `only your own messages lose the photo notes`() {
        fun message(role: String) = Wire.json.decodeFromString<HermesMessage>("""{"role":"$role","content":"Look\n\n[Image attached at: /x.jpg]"}""").toAgent()
        assertEquals(AgentMessage(null, AgentMessage.Role.USER, "Look", photos = 1), message("user"))
        assertEquals(AgentMessage(null, AgentMessage.Role.AGENT, "Look\n\n[Image attached at: /x.jpg]"), message("assistant"))
        assertEquals(AgentMessage.Role.OTHER, message("system").role)
    }

    @Test fun `models keep their provider and the default`() = runBlocking {
        answer("""{"providers":[{"slug":"c","name":"Converge","is_current":true,"is_user_defined":true,"models":["m"]}],"model":"m","provider":"c"}""")
        val options = agent().modelOptions()
        assertEquals(listOf(ProviderModels("c", "Converge", isCurrent = true, isUserDefined = true, models = listOf("m"))), options.providers)
        assertEquals("m" to "c", options.model to options.provider)
    }

    @Test fun `a saved model pick keeps its shape`() {
        // session-models.json and backups hold this.
        assertEquals("""{"model":"m","provider":"c"}""", Wire.json.encodeToString(RunModel("m", "c")))
    }
}
