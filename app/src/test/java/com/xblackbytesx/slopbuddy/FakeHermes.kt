// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy

import com.xblackbytesx.slopbuddy.security.SecretCodec
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest

/** Reversible stand-in for the Keystore in tests (Robolectric has no AndroidKeyStore). */
object FakeCodec : SecretCodec {
    override fun seal(plain: ByteArray, aad: String) = plain.reversedArray()
    override fun open(sealed: ByteArray, aad: String) = sealed.reversedArray()
}

/**
 * A Hermes 1.0 API server in miniature, with the shapes of
 * gateway/platforms/api_server*.py: sessions, a saved transcript, and a run
 * whose events end in an approval request.
 */
class FakeHermes(private val key: String = "test-key") : Dispatcher() {
    val runsStarted = mutableListOf<String>()
    /** Bodies of POST /v1/runs/{id}/approval. */
    val approvals = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** Bodies of POST /api/sessions/{id}/model. */
    val modelLocks = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** Job ids paused, deleted and run through the jobs API. */
    val pausedJobs: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply { add(JOB_BACKUP) }
    val deletedJobs: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    val jobsRun = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** Answer the jobs API with 501, like a Hermes without the cron module. */
    @Volatile var noScheduler = false
    /** Runs finish instead of asking, and s_new then holds the exchange. */
    @Volatile var finishRuns = false
    /** Refuse to start runs, like a Hermes that is overloaded. */
    @Volatile var refuseRuns = false

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        if (path == "/health") return json("""{"status":"ok","platform":"hermes-agent","version":"1.0.0"}""")
        if (request.headers["Authorization"] != "Bearer $key") {
            return json("""{"error":{"message":"Invalid gateway API key (API_SERVER_KEY)","type":"gateway_auth_error"}}""", 401)
        }
        return when {
            path == "/v1/capabilities" -> json(CAPABILITIES)
            path == "/api/sessions" && request.method == "GET" -> json(SESSIONS)
            path == "/api/sessions" && request.method == "POST" -> json("""{"object":"hermes.session","session":{"id":"s_new","source":"api_server"}}""", 201)
            path == "/api/sessions/s_trip" -> json("""{"object":"hermes.session","session":{"id":"s_trip","title":"Weekend in Ghent"}}""")
            path == "/api/sessions/s_trip/messages" -> json(TRIP_MESSAGES)
            path == "/api/sessions/s_new" -> json("""{"object":"hermes.session","session":{"id":"s_new","title":"Tidy up Downloads"}}""")
            path == "/api/sessions/s_new/messages" ->
                if (finishRuns && runsStarted.isNotEmpty()) json(FINISHED_MESSAGES) else json("""{"object":"list","data":[]}""")
            path == "/v1/runs" && refuseRuns -> json("""{"error":{"message":"Too many runs"}}""", 500)
            path == "/v1/runs" && request.method == "POST" -> {
                runsStarted += request.body?.utf8().orEmpty()
                json("""{"run_id":"run_1","status":"started","replayed":false}""", 202)
            }
            path == "/v1/runs/run_1/events" && finishRuns -> if (request.headers["Last-Event-ID"] == null) sse(FINISHED_EVENTS) else sse(": keepalive\n\n")
            path == "/v1/runs/run_1/events" -> if (request.headers["Last-Event-ID"] == null) sse(RUN_EVENTS) else sse(": keepalive\n\n")
            path == "/v1/runs/run_1/approval" && request.method == "POST" -> {
                approvals += request.body?.utf8().orEmpty()
                json("""{"run_id":"run_1","status":"running"}""")
            }
            path == "/api/model/options" -> json(MODEL_OPTIONS)
            path.startsWith("/api/sessions/") && path.endsWith("/model") && request.method == "POST" -> {
                modelLocks += request.body?.utf8().orEmpty()
                json("""{"object":"hermes.session.model_lock","session_id":"s","runtime":{"model_lock":"accepted"}}""")
            }
            path.startsWith("/api/jobs") && noScheduler -> json("""{"error":"Cron module not available"}""", 501)
            path == "/api/jobs" && request.method == "GET" -> json("""{"jobs":[${jobs().joinToString(",")}]}""")
            path.startsWith("/api/jobs/") -> jobAction(path.removePrefix("/api/jobs/"), request.method)
            path == "/v1/runs/run_1" -> json("""{"run_id":"run_1","status":"waiting_for_approval","session_id":"s_new"}""")
            else -> json("""{"error":{"message":"not found"}}""", 404)
        }
    }

    private fun jobAction(rest: String, method: String): MockResponse {
        val id = rest.substringBefore('/')
        val action = rest.substringAfter('/', "")
        if (id !in JOB_IDS || id in deletedJobs) return json("""{"error":"Job not found"}""", 404)
        when {
            method == "DELETE" && action.isEmpty() -> { deletedJobs += id; return json("""{"ok":true}""") }
            action == "pause" -> pausedJobs += id
            action == "resume" -> pausedJobs -= id
            action == "run" -> jobsRun += id
            else -> return json("""{"error":"not found"}""", 404)
        }
        return json("""{"job":${job(id)}}""")
    }

    private fun jobs() = JOB_IDS.filter { it !in deletedJobs }.map { job(it) }

    private fun job(id: String): String {
        val now = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).withNano(0)
        val paused = id in pausedJobs
        val next = if (paused) "null" else "\"${now.plusHours(5).plusMinutes(30)}\""
        val state = if (paused) "paused" else "scheduled"
        return when (id) {
            JOB_TRAIN -> """{"id":"$id","name":"Ghent train prices","prompt":"Check NS and SNCB for a return Utrecht to Ghent on the second weekend of January. Message me when a return drops under €60. Never book.",
                "schedule_display":"0 8 * * *","enabled":${!paused},"state":"$state","next_run_at":$next,"last_run_at":"${now.minusHours(18)}",
                "last_status":"ok","deliver":"telegram:3141","repeat":{"times":null,"completed":3},"live_execution":null}"""
            JOB_DIGEST -> """{"id":"$id","name":"Weekday morning digest","prompt":"Summarize my unread newsletters and the weather.",
                "schedule_display":"30 7 * * 1-5","enabled":${!paused},"state":"$state","next_run_at":$next,"last_run_at":"${now.minusHours(2)}",
                "last_status":"error","last_error":"IMAP login failed: the app password was revoked","deliver":"local","live_execution":null}"""
            else -> """{"id":"$id","name":"Tidy Downloads","prompt":"Move installers older than a month to the archive.",
                "schedule_display":"every 7d","enabled":${!paused},"state":"$state","next_run_at":$next,"last_run_at":null,
                "last_status":null,"deliver":"local","repeat":{"times":4,"completed":1},"live_execution":null}"""
        }
    }

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun sse(body: String) =
        MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(body).build()

    companion object {
        const val JOB_TRAIN = "a1b2c3d4e5f6"
        const val JOB_DIGEST = "0f1e2d3c4b5a"
        const val JOB_BACKUP = "9a8b7c6d5e4f"
        val JOB_IDS = listOf(JOB_TRAIN, JOB_DIGEST, JOB_BACKUP)
        const val MODEL_OPTIONS = """{"providers":[
            {"slug":"custom:converge","name":"Converge","is_current":true,"is_user_defined":true,
             "models":["local/qwen3-30b-a3b","local/gemma-4-27b","trip-planner"],"total_models":3},
            {"slug":"openrouter","name":"OpenRouter","is_current":false,
             "models":["anthropic/claude-sonnet-5.5","google/gemini-3-pro","openai/gpt-5.2"],"total_models":3}
            ],"model":"local/qwen3-30b-a3b","provider":"custom:converge"}"""
        const val CAPABILITIES = """{"object":"hermes.api_server.capabilities","platform":"hermes-agent","model":"hermes-agent",
            "auth":{"type":"bearer","required":true},"features":{"run_submission":true,"run_events_sse":true,"run_stop":true,
            "run_approval_response":true,"session_resources":true,"run_steer":true}}"""

        private val NOW = System.currentTimeMillis() / 1000.0

        val SESSIONS = """{"object":"list","limit":50,"offset":0,"has_more":false,"data":[
            {"id":"s_trip","title":"Weekend in Ghent","source":"api_server","last_active":${NOW - 600},"pinned":true},
            {"id":"s_garden","title":"Watering schedule for the balcony","source":"matrix","last_active":${NOW - 7200}},
            {"id":"s_invoice","title":"Sort the November invoices","source":"api_server","last_active":${NOW - 86400}},
            {"id":"s_backup","title":"Why did last night's backup fail?","source":"cron","last_active":${NOW - 3 * 86400}},
            {"id":"s_recipe","title":null,"preview":"Something vegetarian with leeks","source":"api_server","last_active":${NOW - 6 * 86400}}]}"""

        val TRIP_MESSAGES = """{"object":"list","session_id":"s_trip","data":[
            {"id":1,"role":"user","content":"Plan a relaxed weekend in Ghent for two, by train from Utrecht. We like food more than museums."},
            {"id":2,"role":"assistant","content":"","tool_calls":[
              {"id":"c1","type":"function","function":{"name":"web_search","arguments":"{}"}},
              {"id":"c2","type":"function","function":{"name":"web_search","arguments":"{}"}},
              {"id":"c3","type":"function","function":{"name":"browser_navigate","arguments":"{}"}}]},
            {"id":3,"role":"tool","tool_call_id":"c1","tool_name":"web_search","content":"Utrecht to Ghent: 2 h 40 via Antwerp"},
            {"id":4,"role":"tool","tool_call_id":"c2","tool_name":"web_search","content":"Ghent food halls, Saturday markets"},
            {"id":5,"role":"tool","tool_call_id":"c3","tool_name":"browser_navigate","content":"Vrijdagmarkt opening hours"},
            {"id":6,"role":"assistant","content":"Here's an easy weekend that leaves room to wander.\n\n### Saturday\n- **08:47** train from Utrecht, in Ghent by **11:30**\n- Lunch at the *Groot Vleeshuis* food hall\n- Afternoon along the Graslei, then a canal boat\n\n### Sunday\n- Breakfast at the **Vrijdagmarkt** market\n- Back on the 15:12 train\n\nTickets are cheapest about three weeks ahead. Want me to keep an eye on prices and tell you when they drop?"},
            {"id":7,"role":"user","content":"Yes please, and book nothing without asking me."},
            {"id":8,"role":"assistant","content":"","tool_calls":[{"id":"c4","type":"function","function":{"name":"cronjob","arguments":"{}"}}]},
            {"id":9,"role":"tool","tool_call_id":"c4","tool_name":"cronjob","content":"scheduled daily 08:00"},
            {"id":10,"role":"assistant","content":"Done. I'll check every morning at 8 and message you when a return trip drops under **€60**. I won't book anything myself."}]}"""

        const val FINISHED_MESSAGES = """{"object":"list","data":[
            {"id":1,"role":"user","content":"Which model are you on?"},
            {"id":2,"role":"assistant","content":"I'm running on qwen3-30b-a3b through Converge."}]}"""
        val FINISHED_EVENTS = buildString {
            append(": open\n\n")
            append("id: 1\ndata: {\"event\":\"message.delta\",\"delta\":\"I'm running on qwen3-30b-a3b through Converge.\",\"run_id\":\"run_1\",\"seq\":1}\n\n")
            append("id: 2\ndata: {\"event\":\"run.completed\",\"output\":\"I'm running on qwen3-30b-a3b through Converge.\",\"run_id\":\"run_1\",\"seq\":2}\n\n")
        }
        val RUN_EVENTS = buildString {
            fun ev(seq: Int, body: String) = append("id: $seq\ndata: {$body,\"run_id\":\"run_1\",\"timestamp\":1.0,\"seq\":$seq}\n\n")
            append(": open\n\n")
            ev(1, """"event":"message.delta","delta":"I'll look at what's taking up space first.""""")
            ev(2, """"event":"tool.started","tool":"terminal","preview":"du -sh ~/Downloads/* | sort -h | tail","tool_call_id":"t1"""")
            ev(3, """"event":"tool.completed","tool":"terminal","duration":0.8,"error":false,"tool_call_id":"t1","preview":"14 installers (.dmg, .exe), 6.2 GB""""")
            ev(4, """"event":"message.delta","delta":"\n\nMost of it is 14 old installers, 6.2 GB together. I'd remove those and leave everything else alone.""""")
            ev(5, """"event":"approval.request","request_id":"ap_1","command":"rm ~/Downloads/*.dmg ~/Downloads/*.exe","description":"Delete 14 installer files (6.2 GB) from Downloads","choices":["once","session","always","deny"]""")
        }
    }
}
