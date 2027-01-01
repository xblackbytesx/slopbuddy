// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy

import java.net.URLDecoder
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest

/**
 * An Odysseus 1.0.4 in miniature, with the shapes of its routes/: one
 * account, one session, and a task that wants to send a mail. The run ends
 * in that question, as Odysseus's do, and a yes starts the next run.
 */
class FakeOdysseus : Dispatcher() {
    /** Sessions of sign-ins that still work. */
    val signIns: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    val signedOut = CopyOnWriteArrayList<String>()
    /** Form fields of every POST /api/chat_stream. */
    val posts = CopyOnWriteArrayList<Map<String, String>>()
    val stops = CopyOnWriteArrayList<String?>()
    /** It asks about one exact action, instead of the whole task. */
    @Volatile var exact = false
    /** What /api/auth/status says; the July 2026 images have no auth_enabled in it. */
    @Volatile var status = """{"configured":true,"authenticated":false,"auth_enabled":true}"""
    /** The run never gets anywhere. */
    @Volatile var endless = false
    @Volatile private var logins = 0
    /** Runs and questions are never numbered twice. */
    @Volatile private var turn = 0
    @Volatile private var message: String? = null
    /** null: nothing asked; "": waiting; else the decision. */
    @Volatile private var decision: String? = null

    /** Someone asks the same in the web app, and it waits for an answer there. */
    fun askInWebApp(text: String) { turn++; message = text; decision = "" }

    /** Someone answers in the web app; the work that follows is done at once. */
    fun answerInWebApp(answer: String) { decision = answer }

    override fun dispatch(request: RecordedRequest): MockResponse = synchronized(this) {
        val path = request.url.encodedPath
        val cookie = request.headers["Cookie"]?.removePrefix("odysseus_session=")
        when (path) {
            "/api/auth/status" -> return json(status)
            "/api/auth/login" -> return login(request.body!!.utf8())
            "/api/auth/logout" -> { cookie?.let { signIns -= it; signedOut += it }; return json("""{"ok":true}""") }
        }
        val token = request.headers["Authorization"] == "Bearer $TOKEN"
        if (!token && (cookie == null || cookie !in signIns)) return json("""{"error":"Not authenticated"}""", 401)
        when {
            path == "/api/companion/info" -> json("""{"name":"odysseus","version":"1.0.4","owner":"anna"}""")
            path == "/api/companion/models" -> json("""{"endpoints":[{"endpoint_id":"e1","name":"Home server","endpoint_url":"http://llm/v1","models":["qwen4-30b","gemma4"]}]}""")
            path == "/api/default-chat" -> json("""{"endpoint_id":"e1","endpoint_url":"http://llm/v1","model":"qwen4-30b"}""")
            path == "/api/sessions" -> json("""[{"id":"s1","name":"Dinner with Anna","last_message_at":"2026-12-30T18:00:00"},{"id":"s2","name":"Garden plan","is_important":true,"last_message_at":"2026-12-28T09:00:00"}]""")
            path == "/api/session" -> json("""{"id":"s1","name":"","model":"qwen4-30b"}""")
            path == "/api/history/s1" -> json(history(token))
            path == "/api/chat/stream_status/s1" -> json("""{"status":"${if (endless && message != null) "streaming" else "idle"}"}""")
            path == "/api/chat/resume/s1" -> if (endless && message != null) sse("r$turn", """{"delta":"Looking"}""") else json("""{"detail":"No active run for this session"}""", 404)
            path == "/api/chat/stop/s1" -> { stops += request.headers["X-Odysseus-Run-Id"]; json("""{"stopped":$endless}""").also { endless = false } }
            // A token isn't let near tasks.
            path.startsWith("/api/tasks") && token -> json("""{"detail":"API token not permitted"}""", 403)
            path == "/api/tasks" -> json("""{"tasks":[${tasks()}]}""")
            path.startsWith("/api/tasks/") -> { taskActions += request.method + path.removePrefix("/api/tasks"); json("""{"ok":true}""") }
            path == "/api/chat_stream" -> chat(form(request), token)
            else -> json("""{"detail":"Not found"}""", 404)
        }
    }

    /** Every "METHOD/id/action" on a task. */
    val taskActions = CopyOnWriteArrayList<String>()

    private fun tasks(): String {
        val soon = Instant.now().plusSeconds(5 * 3600 + 1800)
        val earlier = Instant.now().minusSeconds(3 * 3600)
        val news = if ("DELETE/t_news" in taskActions) null else """{"id":"t_news","name":"Morning news","prompt":"Sum up the news in five lines.","schedule":"daily","scheduled_time":"07:30","timezone":"Asia/Tokyo",
            "trigger_type":"schedule","status":"${if ("POST/t_news/pause" in taskActions) "paused" else "active"}","next_run":"$soon","last_run":"$earlier","output_target":"session","session_id":"s1",
            "last_run_status":"success","last_run_result":"Snow in the east, trains run late, and the museum reopens on Friday."}"""
        val waits = """{"id":"t_bills","name":"Check the bills","prompt":"Look for unpaid bills.","schedule":"monthly","scheduled_time":"09:00","scheduled_day":1,"timezone":"UTC","trigger_type":"schedule","status":"paused","output_target":"session","needs_permission":true}"""
        val tidy = """{"id":"t_tidy","name":"Chat Sessions Tidy","trigger_type":"event","trigger_event":"session_created","trigger_count":5,"status":"active","output_target":"none","is_builtin":true}"""
        return listOfNotNull(news, waits, tidy).joinToString(",")
    }

    private fun login(body: String): MockResponse {
        if ("\"password\":\"$PASSWORD\"" !in body) return json("""{"detail":"The name, password or two-step code is not correct"}""", 401)
        val session = "session-${++logins}"
        signIns += session
        return MockResponse.Builder().addHeader("Set-Cookie", "odysseus_session=$session; HttpOnly; Max-Age=604800; Path=/; SameSite=lax")
            .addHeader("Content-Type", "application/json").body("""{"ok":true,"username":"anna"}""").build()
    }

    private fun chat(fields: Map<String, String>, token: Boolean): MockResponse {
        posts += fields
        val answer = fields["tool_approval_decision"]
        if (answer == null) {
            message = fields["message"]
            turn++
            if (endless) return sse("r$turn", """{"delta":"Looking"}""")
            decision = ""
            return sse(
                "r$turn", """{"type":"user_message_saved","id":1}""", """{"delta":"I'll write to Anna."}""",
                """{"type":"tool_start","tool":"send_email","command":"to anna","call_id":"c1"}""",
                """{"type":"tool_output","tool":"send_email","output":"Approval required","approval_required":true,"blocked":true,"call_id":"c1"}""",
                """{"type":"ask_user","data":${card()}}""", "[DONE]",
            )
        }
        if (token) return json("""{"detail":"API tokens cannot approve tools"}""", 403)
        if (decision != "") return json("""{"detail":"This tool approval is invalid, expired, or belongs to another thread."}""", 409)
        decision = answer
        if (answer == "deny") return sse(null, """{"type":"tool_approval_resolved","decision":"deny"}""", "[DONE]")
        return sse(
            "r$turn-yes", """{"type":"tool_start","tool":"send_email","command":"to anna","approved":true,"call_id":"c1"}""",
            """{"type":"tool_output","tool":"send_email","output":"Sent to anna","exit_code":0,"call_id":"c1"}""",
            """{"delta":"Anna has your "}""", """{"delta":"mail."}""", """{"type":"final_response","content":"Anna has your mail."}""", "[DONE]",
        )
    }

    private fun history(token: Boolean): String {
        val said = message ?: return """{"history":[],"name":"Dinner with Anna","total":0}"""
        val you = """{"role":"user","content":"$said","metadata":{"_db_id":1}}"""
        if (endless || decision == null) return """{"history":[$you],"name":"Dinner with Anna","total":1}"""
        val state = if (decision == "") "\"available\":${!token}" else "\"available\":false,\"resolved\":\"$decision\""
        val asks = """{"role":"assistant","content":"Allow this task to continue?","metadata":{"_db_id":2,"timestamp":"${Instant.now()}",
            "tool_events":[{"tool":"send_email","command":"to anna","output":"Approval required","ask_user":${card().dropLast(1)},$state}}]}}"""
        val done = """{"role":"assistant","content":"Anna has your mail.","metadata":{"_db_id":3,"tool_events":[{"tool":"send_email","command":"to anna","output":"Sent to anna"}]}}"""
        val all = listOfNotNull(you, asks, done.takeIf { decision!!.startsWith("approve") })
        return """{"history":[${all.joinToString(",")}],"name":"Dinner with Anna","total":${all.size}}"""
    }

    private fun card(): String {
        val options = if (exact) {
            """[{"label":"Allow once","value":"approve_task"},{"label":"Deny","value":"deny"}]"""
        } else {
            """[{"label":"Allow for this task","value":"approve_task"},{"label":"Allow for this chat session","value":"approve"},{"label":"Deny","value":"deny"}]"""
        }
        return """{"kind":"tool_approval","approval_id":"ap_$turn","question":"Allow this task to continue?","description":"It read a web page before this, so it asks before it sends a mail.",
            "options":$options,"action":{"tool":"send_email","content":"To: anna@example.org  Subject: Dinner on Friday"}}""".replace("\n", " ")
    }

    private fun form(request: RecordedRequest) = request.body!!.utf8().split('&').associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun sse(runId: String?, vararg events: String) = MockResponse.Builder().addHeader("Content-Type", "text/event-stream")
        .apply { if (runId != null) addHeader("X-Odysseus-Run-Id", runId) }
        .body(events.joinToString("") { "data: $it\n\n" }).build()

    companion object {
        const val TOKEN = "ody_test"
        const val PASSWORD = "correct horse"
    }
}
