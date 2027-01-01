// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.odysseus

import com.xblackbytesx.slopbuddy.protocol.agent.AgentJob
import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.agent.AgentMessage
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalRequest
import com.xblackbytesx.slopbuddy.protocol.agent.RunEvent
import com.xblackbytesx.slopbuddy.protocol.agent.RunImage
import com.xblackbytesx.slopbuddy.protocol.agent.RunModel
import com.xblackbytesx.slopbuddy.protocol.agent.RunRef
import java.net.URLDecoder
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** The wire of decision 43, with the shapes of Odysseus v1.0.4's own routes. */
class OdysseusAgentTest {
    private val server = MockWebServer()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    /** Answers per "METHOD path": one after the other, and the last one for good. */
    private val answers = ConcurrentHashMap<String, ConcurrentLinkedQueue<MockResponse>>()
    private val run = RunRef("s1", "r1")

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                val queue = answers["${request.method} ${request.url.encodedPath}"] ?: return json("""{"detail":"Not found"}""", 404)
                return if (queue.size > 1) queue.poll()!! else queue.peek()!!
            }
        }
        server.start()
        on("GET /api/chat/stream_status/s1", json("""{"status":"idle"}"""))
        on("GET /api/history/s1", json("""{"history":[],"name":"","total":0}"""))
    }

    @After fun stop() = server.close()

    private fun on(route: String, vararg responses: MockResponse) { answers[route] = ConcurrentLinkedQueue(responses.toList()) }

    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun sse(runId: String?, vararg events: String) = MockResponse.Builder()
        .addHeader("Content-Type", "text/event-stream")
        .apply { if (runId != null) addHeader("X-Odysseus-Run-Id", runId) }
        .body(events.joinToString("") { (if (it.startsWith("event:")) it else "data: $it") + "\n\n" }).build()

    private fun client(credential: OdysseusCredential?) = OdysseusClient(server.url("/"), credential, Wire.baseClient())
    private fun signedIn() = OdysseusAgent(client(OdysseusCredential.SignIn("sess")), signedIn = true, lookAgainAfter = listOf(1, 1))
    private fun limited() = OdysseusAgent(client(OdysseusCredential.Token("ody_x")), signedIn = false, lookAgainAfter = listOf(1, 1))

    private fun sent(path: String) = asked.filter { it.url.encodedPath == path }
    private fun form(request: RecordedRequest) = request.body!!.utf8().split('&').associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    private val wide = """{"kind":"tool_approval","approval_id":"ap1","question":"Allow this task to continue?","description":"It read a web page.",
        "options":[{"label":"Allow for this task","value":"approve_task"},{"label":"Allow for this chat session","value":"approve"},{"label":"Deny","value":"deny"}],
        "action":{"tool":"send_email","content":"{\"to\":\"anna\"}"}}""".replace("\n", " ")
    private val exact = """{"kind":"tool_approval","approval_id":"ap2","question":"Allow this exact operation?",
        "options":[{"label":"Allow once","value":"approve_task"},{"label":"Deny","value":"deny"}],"action":{"tool":"bash","content":"rm old.txt"}}""".replace("\n", " ")

    private fun asks(card: String, extra: String, timestamp: Instant = Instant.now()) =
        """{"history":[{"role":"user","content":"Mail Anna"},{"role":"assistant","content":"Allow?","metadata":{"_db_id":7,"timestamp":"$timestamp",
            "tool_events":[{"tool":"web_search","command":"anna","output":"found"},{"tool":"send_email","ask_user":${card.dropLast(1)},$extra}}]}}],"total":2}"""

    // -- signing in ---------------------------------------------------------------------

    @Test fun `a sign-in gives a session that every request carries, and nothing else`() = runBlocking {
        on("POST /api/auth/login", MockResponse.Builder().addHeader("Set-Cookie", "odysseus_session=abc; HttpOnly; Max-Age=604800; Path=/; SameSite=lax; Secure").body("""{"ok":true}""").build())
        val signed = client(null).signIn("anna", "pw", "123456")
        assertEquals("abc", signed.session)
        assertTrue(signed.until!! > System.currentTimeMillis() + 6L * 24 * 3600 * 1000)
        assertEquals("""{"username":"anna","password":"pw","remember":true,"totp_code":"123456"}""", asked.single().body!!.utf8())
        assertFalse("abc" in signed.toString())

        on("GET /api/sessions", json("[]"))
        signedIn().sessions()
        assertEquals("odysseus_session=sess", asked.last().headers["Cookie"])
        assertNull(asked.last().headers["Authorization"])
        limited().sessions()
        assertEquals("Bearer ody_x", asked.last().headers["Authorization"])
        assertNull(asked.last().headers["Cookie"])
    }

    @Test fun `an ended sign-in, a refused token and a forbidden route are three different things`() = runBlocking {
        on("GET /api/sessions", json("""{"error":"Not authenticated"}""", 401))
        try { signedIn().sessions(); fail() } catch (e: WireError.SignedOut) { /* as it should be */ }
        try { limited().sessions(); fail() } catch (e: WireError.Unauthorized) { assertEquals(401, e.status) }
        on("GET /api/sessions", json("""{"error":"Not for tokens"}""", 403))
        try { limited().sessions(); fail() } catch (e: WireError.Server) { assertEquals("Not for tokens", e.message) }
        // Following a run as well: the hub must see it, not retry forever.
        on("GET /api/chat/resume/s1", json("""{"error":"Not authenticated"}""", 401))
        try { signedIn().runEvents(run, null).toList(); fail() } catch (e: WireError.SignedOut) { /* as it should be */ }
    }

    // -- sessions -----------------------------------------------------------------------

    @Test fun `sessions come all at once, in UTC, with stars as pins`() = runBlocking {
        on("GET /api/sessions", json("""[{"id":"a","name":"Trip","is_important":true,"last_message_at":"2027-01-01T10:00:00.5"},{"id":"b","name":"","updated_at":"2027-01-01T10:00:00Z"}]"""))
        val page = signedIn().sessions()
        assertFalse(page.hasMore)
        assertEquals(Instant.parse("2027-01-01T10:00:00.5Z").toEpochMilli() / 1000.0, page.sessions[0].lastActive!!, 0.001)
        assertTrue(page.sessions[0].pinned)
        assertNull(page.sessions[1].title)
        assertTrue(signedIn().sessions(offset = 50).sessions.isEmpty())
    }

    @Test fun `a new session gets the picked model, the default, or the first there is`() = runBlocking {
        on("GET /api/companion/models", json("""{"endpoints":[{"endpoint_id":"e0","models":[]},{"endpoint_id":"e1","name":"Home","endpoint_url":"http://h/v1","models":["small","big"]}]}"""))
        on("POST /api/session", json("""{"id":"s1","name":"","model":"big"}"""))
        suspend fun created(model: RunModel?, default: String): Map<String, String> {
            on("GET /api/default-chat", json(default))
            assertEquals("s1", signedIn().createSession(model).id)
            return form(sent("/api/session").last())
        }
        val none = """{"endpoint_id":"","endpoint_url":"","model":""}"""
        assertEquals(mapOf("endpoint_id" to "e1", "model" to "big"), created(RunModel("big", "e1"), none))
        assertEquals("big", created(null, """{"endpoint_id":"e1","model":"big"}""")["model"])
        assertEquals("small", created(null, none)["model"])
        on("GET /api/companion/models", json("""{"endpoints":[]}"""))
        try { signedIn().createSession(null); fail() } catch (e: WireError.Server) { assertTrue("no model" in e.message!!) }
    }

    @Test fun `a saved answer becomes its steps, its thinking and its text`() = runBlocking {
        on("GET /api/history/s1", json("""{"history":[
            {"role":"user","content":"[1 media attachment omitted from history view]","metadata":{"_db_id":1,"attachments":[{"id":"u","mime":"image/jpeg"},{"id":"d","mime":"application/pdf"}]}},
            {"role":"assistant","content":"Done.","metadata":{"_db_id":2,"thinking":"Hm","tool_events":[{"tool":"bash","command":"ls","output":"a.txt"}]}},
            {"role":"assistant","content":"Which day?","metadata":{"_db_id":3,"tool_events":[{"tool":"ask_user","ask_user":{"question":"Which day?","options":[{"label":"Monday"},{"label":"Later","description":"next week"}]}}]}},
            {"role":"system","content":"x"}],"total":4}"""))
        val m = signedIn().messages("s1")
        assertEquals(AgentMessage("1", AgentMessage.Role.USER, "", 1), m[0])
        assertEquals("Hm", m[1].thinking)
        assertEquals(AgentMessage.ToolCall("2:0", "bash", "ls"), m[1].toolCalls.single())
        assertEquals("a.txt" to "2:0", m[2].text to m[2].toolCallId)
        assertEquals("Done.", m[3].text)
        assertEquals("Which day?\n\n- Monday\n- Later: next week", m[6].text)
        assertEquals(AgentMessage.Role.OTHER, m.last().role)
        assertEquals(m.size, m.map { it.id }.distinct().size)
    }

    // -- runs ---------------------------------------------------------------------------

    @Test fun `a run is read from the stream that started it, then replayed from where it was`() = runBlocking {
        val events = arrayOf(
            """{"type":"agent_step"}""", """{"delta":"Hm","thinking":true}""", """{"delta":"Looking"}""",
            """{"type":"tool_start","tool":"web_search","command":"ghent","call_id":"c1"}""",
            """{"type":"tool_output","tool":"web_search","output":"3 results","exit_code":0,"call_id":"c1"}""",
            """{"delta":"Sunny"}""", """{"type":"final_response","content":"Sunny."}""", "[DONE]",
        )
        on("POST /api/chat_stream", sse("r1", *events))
        val agent = signedIn()
        assertEquals("r1", agent.startRun("s1", "Weather?", RunModel("big", "e1"), emptyList()))
        val fields = form(sent("/api/chat_stream").single())
        assertEquals(mapOf("session" to "s1", "message" to "Weather?", "mode" to "agent", "allow_web_search" to "true", "selected_model" to "big", "selected_endpoint_id" to "e1"), fields)
        val all = agent.runEvents(run, null).toList()
        assertEquals(listOf(
            RunEvent.Reasoning(1, "Hm"), RunEvent.Delta(2, "Looking"), RunEvent.ToolStarted(3, "web_search", "ghent", "c1"),
            RunEvent.ToolCompleted(4, "web_search", null, false, "3 results", "c1"), RunEvent.Delta(5, "Sunny"), RunEvent.FinalText(6, "Sunny."), RunEvent.Completed(7, null),
        ), all)
        assertTrue(sent("/api/chat/resume/s1").isEmpty())

        on("GET /api/chat/resume/s1", sse("r1", *events))
        assertEquals(all.drop(4), agent.runEvents(run, afterSeq = 4).toList())
    }

    @Test fun `thinking, problems and steps that failed are told apart`() = runBlocking {
        suspend fun events(vararg e: String): List<RunEvent> {
            on("GET /api/chat/resume/s1", sse("r1", *e))
            return signedIn().runEvents(run, null).toList()
        }
        assertEquals(listOf(RunEvent.Delta(0, "a"), RunEvent.TextWasThinking(1), RunEvent.Completed(2, null)), events("""{"delta":"a"}""", """{"delta":"</think>"}""", "[DONE]"))
        val problem = "event: error\ndata: {\"error\":\"No such model\",\"status\":404}"
        assertEquals(listOf(RunEvent.Failed(1, "No such model")), events(problem, "[DONE]"))
        // It recovered: the answer counts.
        assertEquals(listOf(RunEvent.Delta(1, "Hi"), RunEvent.Completed(2, null)), events(problem, """{"delta":"Hi"}""", "[DONE]"))
        assertEquals(listOf(RunEvent.Failed(1, "Out of room")), events("""{"type":"agent_terminal","data":{"failure":{"message":"Out of room"}}}""", "[DONE]"))
        assertTrue((events("""{"type":"tool_output","tool":"bash","output":"x","exit_code":1}""")[0] as RunEvent.ToolCompleted).failed)
        // Anything unknown, or not JSON at all, is passed over.
        assertEquals(listOf(RunEvent.Completed(3, null)), events("""{"type":"new_thing"}""", "nonsense", "[1]", "[DONE]"))
        // The choices of a question survive the final text that follows them.
        assertEquals(
            listOf(RunEvent.FinalText(1, "Which?"), RunEvent.Interim(2, "- A\n- B", false), RunEvent.Completed(2, null)),
            events("""{"type":"ask_user","data":{"question":"Which?","options":[{"label":"A"},{"label":"B"}]}}""", """{"type":"final_response","content":"Which?"}""", "[DONE]"),
        )
    }

    @Test fun `photos are uploaded first and go along by id`() = runBlocking {
        on("POST /api/upload", json("""{"files":[{"id":"u1.jpg"},{"id":"u2.png"}]}"""))
        on("POST /api/chat_stream", sse("r1", "[DONE]"))
        val two = listOf(RunImage("image/jpeg", byteArrayOf(1)), RunImage("image/png", byteArrayOf(2)))
        signedIn().startRun("s1", "", null, two)
        val upload = sent("/api/upload").single().body!!.utf8()
        assertTrue("filename=\"photo-1.jpeg\"" in upload && "filename=\"photo-2.png\"" in upload)
        assertEquals("""["u1.jpg","u2.png"]""", form(sent("/api/chat_stream").single())["attachments"])
        // One that was not taken: nothing is sent without it.
        on("POST /api/upload", json("""{"files":[{"id":"u1.jpg"}]}"""))
        try { signedIn().startRun("s1", "", null, two); fail() } catch (e: WireError.Server) { assertEquals(1, sent("/api/chat_stream").size) }
    }

    @Test fun `a message never cancels work that is already going on`() = runBlocking {
        on("GET /api/chat/stream_status/s1", json("""{"status":"streaming","detached":true}"""))
        try { signedIn().startRun("s1", "Hi", null, emptyList()); fail() } catch (e: WireError.Server) { assertEquals("busy", e.code) }
        assertTrue(sent("/api/chat_stream").isEmpty())
    }

    @Test fun `a send without an answer is looked for, never repeated`() = runBlocking {
        val drop = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
        val idle = json("""{"status":"idle"}""")
        on("POST /api/chat_stream", drop)

        // It works: follow it.
        on("GET /api/chat/stream_status/s1", idle, json("""{"status":"streaming"}"""))
        on("GET /api/chat/resume/s1", sse("r9", """{"delta":"Hi"}""", "[DONE]"))
        val agent = signedIn()
        assertEquals("r9", agent.startRun("s1", "Hello", null, emptyList()))
        assertEquals(RunEvent.Delta(0, "Hi"), agent.runEvents(RunRef("s1", "r9"), null).toList().first())
        val posts = sent("/api/chat_stream").size

        // It is over already: its history says how it ended.
        on("GET /api/chat/stream_status/s1", idle)
        on("GET /api/chat/resume/s1", json("""{"detail":"No active run for this session"}""", 404))
        on("GET /api/history/s1", json("""{"history":[],"total":2}"""), json("""{"history":[{"role":"user","content":"Hello"},{"role":"assistant","content":"Hi there"}],"total":4}"""))
        val id = agent.startRun("s1", "Hello", null, emptyList())
        assertTrue(agent.runEvents(RunRef("s1", id), null).toList().isEmpty())
        assertEquals(RunEvent.Completed(null, "Hi there"), agent.outcome(RunRef("s1", id)))

        // No trace of it: it goes back into the box. An older message with the same words is no trace.
        on("GET /api/history/s1", json("""{"history":[{"role":"user","content":"Hello"}],"total":1}"""))
        try { agent.startRun("s1", "Hello", null, emptyList()); fail() } catch (e: WireError.Unreachable) { /* as it should be */ }

        // Nobody can tell.
        on("GET /api/history/s1", json("""{"history":[],"total":1}"""), drop)
        try { agent.startRun("s1", "Hello", null, emptyList()); fail() } catch (e: WireError.Unsure) { /* as it should be */ }
        assertEquals("one post per send", posts + 3, sent("/api/chat_stream").size)
    }

    @Test fun `how a run ended is read from the history`() = runBlocking {
        suspend fun outcome(last: String): RunEvent? {
            on("GET /api/history/s1", json("""{"history":[{"role":"user","content":"Hi"}$last],"total":2}"""))
            return signedIn().outcome(run)
        }
        assertTrue(outcome("") is RunEvent.Failed)
        assertEquals(RunEvent.Completed(null, "Hey"), outcome(""",{"role":"assistant","content":"Hey"}"""))
        assertEquals(RunEvent.Cancelled(null), outcome(""",{"role":"assistant","content":"He","metadata":{"stopped":true}}"""))
        assertEquals(RunEvent.Failed(null, "Overloaded"), outcome(""",{"role":"assistant","content":"","metadata":{"failure":{"message":"Overloaded"}}}"""))
        on("GET /api/chat/stream_status/s1", json("""{"status":"streaming"}"""))
        assertNull(signedIn().outcome(run))
    }

    @Test fun `stop names the run, and on a waiting question it means no`() = runBlocking {
        on("POST /api/chat/stop/s1", json("""{"stopped":true}"""))
        val agent = signedIn()
        agent.stop(run)
        assertEquals("r1", sent("/api/chat/stop/s1").single().headers["X-Odysseus-Run-Id"])
        assertEquals(RunEvent.Cancelled(null), agent.outcome(run))

        on("POST /api/chat/stop/s1", json("""{"stopped":false}"""))
        on("POST /api/chat_stream", sse(null, """{"type":"tool_approval_resolved","decision":"deny"}""", "[DONE]"))
        on("GET /api/history/s1", json(asks(wide, "\"available\":true")))
        val waiting = signedIn()
        waiting.stop(run)
        assertEquals("deny", form(sent("/api/chat_stream").single())["tool_approval_decision"])
        assertEquals(RunEvent.Cancelled(null), waiting.outcome(run))
    }

    // -- approvals ----------------------------------------------------------------------

    @Test fun `a wide yes is never shown as a small one`() = runBlocking {
        suspend fun request(card: String): ApprovalRequest {
            on("GET /api/chat/resume/s1", sse("r1", """{"type":"tool_output","tool":"x","approval_required":true,"blocked":true}""", """{"type":"ask_user","data":$card}""", "[DONE]"))
            // The run ends there, but the turn doesn't.
            return (signedIn().runEvents(run, null).toList().single() as RunEvent.ApprovalRequested).request
        }
        assertEquals(
            ApprovalRequest("ap1", "send_email\n{\"to\":\"anna\"}", "It read a web page.", listOf(ApprovalChoice.TASK, ApprovalChoice.SESSION, ApprovalChoice.DENY)),
            request(wide),
        )
        assertEquals(ApprovalRequest("ap2", "rm old.txt", "Allow this exact operation?", listOf(ApprovalChoice.ONCE, ApprovalChoice.DENY)), request(exact))
    }

    @Test fun `each answer sends the word Odysseus means by it, and yes goes on in a new run`() = runBlocking {
        val agent = signedIn()
        val request = approvalRequest(Wire.json.parseToJsonElement(wide) as kotlinx.serialization.json.JsonObject, canAnswer = true)
        on("POST /api/chat_stream", sse("r2", """{"delta":"Sent."}""", "[DONE]"))
        assertEquals(RunEvent.ContinuedIn(null, "r2"), agent.answer(run, request, ApprovalChoice.TASK))
        assertEquals("Sent.", (agent.runEvents(RunRef("s1", "r2"), null).toList().first() as RunEvent.Delta).text)
        agent.answer(run, request, ApprovalChoice.SESSION)
        on("POST /api/chat_stream", sse(null, """{"type":"tool_approval_resolved","decision":"deny"}""", "[DONE]"))
        assertEquals(RunEvent.Completed(null, null), agent.answer(run, request, ApprovalChoice.DENY))
        val sent = sent("/api/chat_stream").map(::form)
        assertEquals(listOf("approve_task", "approve", "deny"), sent.map { it["tool_approval_decision"] })
        assertTrue(sent.all { it["tool_approval_id"] == "ap1" && "message" !in it })
        // A choice that was not offered is never sent.
        assertTrue(runCatching { agent.answer(run, request, ApprovalChoice.ONCE) }.isFailure)
        on("POST /api/chat_stream", json("""{"detail":"This tool approval is invalid, expired, or belongs to another thread."}""", 409))
        try { agent.answer(run, request, ApprovalChoice.TASK); fail() } catch (e: WireError.Server) { assertEquals("expired", e.code) }
    }

    @Test fun `a question keeps waiting until it is answered or too old`() = runBlocking {
        on("GET /api/history/s1", json(asks(wide, "\"available\":true")))
        assertEquals("ap1", (signedIn().outcome(run) as RunEvent.ApprovalRequested).request.requestId)
        on("GET /api/history/s1", json(asks(wide, "\"available\":false")))
        assertTrue(signedIn().outcome(run) is RunEvent.Failed)
        on("GET /api/history/s1", json(asks(wide, "\"available\":false,\"resolved\":\"deny\"")))
        assertTrue(signedIn().outcome(run) is RunEvent.Completed)

        // A token sees the question, but not as one it can answer.
        on("GET /api/history/s1", json(asks(wide, "\"available\":false")))
        val seen = (limited().outcome(run) as RunEvent.ApprovalRequested).request
        assertEquals("Odysseus" to emptyList<ApprovalChoice>(), seen.answerIn to seen.choices)
        on("GET /api/history/s1", json(asks(wide, "\"available\":false", Instant.now().minusSeconds(660))))
        assertTrue(limited().outcome(run) is RunEvent.Failed)
    }

    @Test fun `another run in the session is ours only after a yes`() = runBlocking {
        on("GET /api/chat/resume/s1", sse("r2", """{"delta":"x"}""", "[DONE]"))
        on("GET /api/history/s1", json(asks(wide, "\"available\":false,\"resolved\":\"approve_task\"")))
        assertEquals(listOf(RunEvent.ContinuedIn(null, "r2")), signedIn().runEvents(run, null).toList())
        on("GET /api/history/s1", json("""{"history":[{"role":"user","content":"Something else"}],"total":1}"""))
        assertEquals(listOf(RunEvent.Completed(null, null)), signedIn().runEvents(run, null).toList())
    }

    @Test fun `work and questions from the web app are found`() = runBlocking {
        assertNull(signedIn().ongoing("s1"))
        on("GET /api/history/s1", json(asks(wide, "\"available\":true")))
        val waiting = signedIn().ongoing("s1")!!
        assertEquals("waiting-ap1" to "Mail Anna", waiting.runId to waiting.yourText)
        assertEquals(listOf("web_search", "send_email"), waiting.soFar.first().toolCalls.map { it.name })
        on("GET /api/chat/stream_status/s1", json("""{"status":"streaming"}"""))
        on("GET /api/chat/resume/s1", sse("r5", "[DONE]"))
        assertEquals("r5", signedIn().ongoing("s1")!!.runId)
    }

    // -- models -------------------------------------------------------------------------

    private fun task(id: String, more: String) = """{"id":"$id","name":"$id","status":"active","trigger_type":"schedule","output_target":"session"$more}"""

    @Test fun `tasks say when they run, how they went and where results are`() = runBlocking {
        on("GET /api/tasks", json("""{"tasks":[
            ${task("daily", ""","schedule":"daily","scheduled_time":"08:05","timezone":"Europe/Amsterdam","next_run":"2027-01-02T07:05:00Z","last_run":"2027-01-01T07:05:00Z","session_id":"s9","last_run_status":"success","last_run_result":"Rain.","unknown":1""")},
            ${task("weekly", ""","schedule":"weekly","scheduled_time":"21:30","scheduled_day":6,"last_run_status":"error","last_run_result":"No model"""")},
            ${task("monthly", ""","schedule":"monthly","scheduled_time":"09:00","scheduled_day":15,"last_run_status":"running"""")},
            ${task("event", ""","schedule":null,"trigger_type":"event","trigger_event":"session_created","trigger_count":5""").replace("\"trigger_type\":\"schedule\",", "")},
            {"id":"cron","schedule":"cron","cron_expression":"0 */2 * * *","status":"paused","is_builtin":true,"output_target":"none","next_run":"2027-01-02T07:00:00Z","needs_permission":true},
            {"id":"once","schedule":"once","status":"completed"}
        ]}"""))
        val jobs = signedIn().jobs()!!.associateBy { it.id }
        val daily = jobs.getValue("daily")
        assertEquals("5 8 * * *" to "Europe/Amsterdam", daily.schedule to daily.zone)
        assertEquals("s9" to "Rain.", daily.resultSessionId to daily.lastResult)
        assertEquals(AgentJob.State.SCHEDULED, daily.state)
        // Odysseus counts days from Monday, cron from Sunday.
        assertEquals("30 21 * * 0" to "UTC", jobs.getValue("weekly").let { it.schedule to it.zone })
        assertEquals(AgentJob.State.FAILED to "No model", jobs.getValue("weekly").let { it.state to it.lastError })
        assertEquals("0 9 15 * *" to AgentJob.State.RUNNING, jobs.getValue("monthly").let { it.schedule to it.state })
        assertEquals("After every 5 new chats", jobs.getValue("event").schedule)
        val cron = jobs.getValue("cron")
        assertEquals("0 */2 * * *" to AgentJob.State.PAUSED, cron.schedule to cron.state)
        assertTrue(cron.builtIn && cron.nextRunAt == null && cron.deliverTargets.isEmpty())
        assertEquals("Odysseus", cron.allowIn)
        assertEquals(AgentJob.State.DONE, jobs.getValue("once").state)
        assertEquals("true", sent("/api/tasks").single().url.queryParameter("include_last_run"))
    }

    @Test fun `a token has no tasks, and doesn't ask for them`() = runBlocking {
        assertNull(limited().jobs())
        assertTrue(asked.isEmpty())
    }

    @Test fun `a task is run, paused and deleted, and a pause that is undone says so`() = runBlocking {
        fun listed(status: String, builtin: Boolean) = json("""{"tasks":[{"id":"t 1","status":"$status","is_builtin":$builtin}]}""")
        for (action in listOf("run", "pause", "resume")) on("POST /api/tasks/t%201/$action", json("""{"ok":true}"""))
        on("DELETE /api/tasks/t%201", json("""{"ok":true}"""))
        on("GET /api/tasks", listed("paused", false))
        assertTrue(signedIn().pauseJob("t 1").isPaused)
        on("GET /api/tasks", listed("active", true))
        signedIn().runJob("t 1")
        assertEquals(1, sent("/api/tasks/t%201/run").size)
        try {
            signedIn().pauseJob("t 1")
            fail("the pause didn't stick")
        } catch (e: WireError.Server) {
            assertTrue(e.message!!, "switched this back on" in e.message!!)
        }
        signedIn().deleteJob("t 1")
        assertEquals("DELETE", sent("/api/tasks/t%201").single().method)
    }

    @Test fun `models come per endpoint and are saved with all three fields`() = runBlocking {
        on("GET /api/companion/models", json("""{"endpoints":[{"endpoint_id":"e1","name":"Home","endpoint_url":"http://h/v1","models":["small","big"]}]}"""))
        on("GET /api/default-chat", json("""{"endpoint_id":"e1","endpoint_url":"http://h/v1","model":"small"}"""))
        on("PATCH /api/session/s1", json("""{"id":"s1"}"""))
        val options = signedIn().modelOptions()
        assertEquals("small" to "e1", options.model to options.provider)
        assertTrue(options.providers.single().isCurrent)
        signedIn().saveModel("s1", RunModel("big", "e1"))
        assertEquals(mapOf("model" to "big", "endpoint_url" to "http://h/v1", "endpoint_id" to "e1"), form(asked.last()))
    }
}
