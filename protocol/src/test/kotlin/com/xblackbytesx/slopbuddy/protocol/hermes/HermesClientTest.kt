// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.hermes

import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.agent.RunEvent
import com.xblackbytesx.slopbuddy.protocol.agent.RunImage
import com.xblackbytesx.slopbuddy.protocol.agent.RunModel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class HermesClientTest {
    private val server = MockWebServer()
    // MockWebServer listens on loopback, which the cleartext guard allows.
    private val http: OkHttpClient = Wire.baseClient()

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun client(profile: String? = null) =
        HermesClient(HermesEndpoint(server.url("/"), apiKey = "k-123", profile = profile), http)

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    @Test fun `sessions send the bearer key and parse leniently`() = runBlocking {
        server.enqueue(json("""{"object":"list","data":[{"id":"api_1","title":"Plan trip","pinned":true,"preview":"Hi",
            "last_active":1765400000.5,"novel":"field"}],"limit":50,"offset":0,"has_more":false}"""))
        val page = client().sessions()
        val req = server.takeRequest()
        assertEquals("Bearer k-123", req.headers["Authorization"])
        assertEquals("/api/sessions?limit=50&offset=0", req.target)
        assertEquals("Plan trip", page.data.single().title)
    }

    @Test fun `health is asked without the key`() = runBlocking {
        server.enqueue(json("""{"status":"ok","platform":"hermes-agent","version":"1.0.0"}"""))
        assertEquals("1.0.0", client().health().version)
        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test fun `an answer cut off halfway is a network error, not a crash`() = runBlocking {
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "application/json").body("x".repeat(20_000))
                .onResponseBody(SocketEffect.CloseSocket()).build(),
        )
        val error = runCatching { client().sessions() }.exceptionOrNull()
        assertTrue("$error", error is WireError.Unreachable)
    }

    @Test fun `odd shapes inside a message are skipped`() = runBlocking {
        server.enqueue(json("""{"data":[{"id":1,"role":"assistant","content":[{"type":{"odd":1},"text":["no"]},{"type":"text","text":"yes"}],
            "tool_calls":[{"function":{"name":["odd"]}}]}]}"""))
        assertEquals("yes", client().messages("s").data.single().text)
    }

    @Test fun `profiles are addressed under p`() = runBlocking {
        server.enqueue(json("""{"object":"list","data":[]}"""))
        client(profile = "partner").sessions()
        assertTrue(server.takeRequest().target.startsWith("/p/partner/api/sessions"))
    }

    @Test fun `session ids are path-encoded`() = runBlocking {
        server.enqueue(json("""{"object":"list","data":[]}"""))
        client().messages("a/b c")
        assertTrue(server.takeRequest().target.startsWith("/api/sessions/a%2Fb%20c/messages?order=latest"))
    }

    @Test fun `a run is started with the session and an idempotency key`() = runBlocking {
        server.enqueue(json("""{"run_id":"run_9","status":"started","replayed":false}""", code = 202))
        val accepted = client().startRun("api_1", "Hello", idempotencyKey = "idem-1")
        val req = server.takeRequest()
        assertEquals("run_9", accepted.runId)
        assertEquals("idem-1", req.headers["Idempotency-Key"])
        assertEquals("""{"input":"Hello","session_id":"api_1"}""", req.body!!.utf8())
    }

    @Test fun `events resume after the last seq and end when the stream closes`() = runBlocking {
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(
                ": open\n\n" +
                    "id: 5\ndata: {\"event\":\"message.delta\",\"delta\":\"Hi\",\"seq\":5}\n\n" +
                    ": keepalive\n\n" +
                    "id: 6\ndata: {\"event\":\"run.completed\",\"output\":\"Hi\",\"seq\":6}\n\n" +
                    ": stream closed\n\n",
            ).build(),
        )
        val events = client().runEvents("run_9", afterSeq = 4).toList()
        assertEquals("4", server.takeRequest().headers["Last-Event-ID"])
        assertEquals(listOf(RunEvent.Delta(5, "Hi"), RunEvent.Completed(6, "Hi")), events)
    }

    @Test fun `errors map to typed wire errors`() = runBlocking {
        server.enqueue(json("""{"error":{"message":"Invalid gateway API key (API_SERVER_KEY)","type":"gateway_auth_error"}}""", 401))
        server.enqueue(json("""{"error":{"message":"Run has no pending approval: run_1","code":"approval_not_pending"}}""", 409))
        try { client().capabilities(); fail() } catch (e: WireError.Unauthorized) {
            assertEquals("Invalid gateway API key (API_SERVER_KEY)", e.message)
        }
        try { client().respondToApproval("run_1", ApprovalChoice.ONCE, "ap_1"); fail() } catch (e: WireError.Server) {
            assertEquals("approval_not_pending", e.code)
        }
    }

    @Test fun `redirects are never followed with the key`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://elsewhere.example/").build())
        try { client().sessions(); fail() } catch (e: WireError.Redirected) {
            assertEquals("https://elsewhere.example/", e.location)
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun `capabilities expose what SlopBuddy needs`() = runBlocking {
        server.enqueue(json("""{"object":"hermes.api_server.capabilities","model":"hermes-agent","auth":{"type":"bearer","required":true},
            "features":{"run_submission":true,"run_events_sse":true,"run_stop":true,"run_approval_response":true,
            "session_resources":true,"session_continuity_header":"X-Hermes-Session-Id"}}"""))
        val caps = client().capabilities()
        assertTrue(caps.missingForSlopBuddy.isEmpty())
        assertTrue(caps.auth?.required == true)
        assertFalse(caps.has("session_continuity_header"))
    }

    @Test fun `messages read string and part content`() = runBlocking {
        server.enqueue(json("""{"object":"list","session_id":"s","data":[
            {"id":1,"role":"user","content":"Hi"},
            {"id":2,"role":"assistant","content":[{"type":"output_text","text":"Hello"},{"type":"image_url","image_url":{"url":"x"}}],
             "tool_calls":[{"id":"c","type":"function","function":{"name":"web_search","arguments":"{}"}}]},
            {"id":3,"role":"tool","tool_name":"web_search","content":"results"}]}"""))
        val page = client().messages("s")
        assertEquals(listOf("Hi", "Hello", "results"), page.data.map { it.text })
        assertEquals(listOf("web_search"), page.data[1].requestedToolCalls.map { it.second })
        assertEquals("2", page.data[1].savedId)
    }

    @Test fun `model options read the picker inventory and skip setup rows`() = runBlocking {
        server.enqueue(json("""{"providers":[
            {"slug":"custom:converge","name":"Converge","is_current":true,"is_user_defined":true,
             "models":["trip-planner","local/qwen3-30b-a3b"],"total_models":2,"source":"user-config",
             "capabilities":{"trip-planner":{"fast":false,"reasoning":true}}},
            {"slug":"openrouter","name":"OpenRouter","is_current":false,"is_user_defined":false,
             "models":["anthropic/claude-sonnet-5.5"],"total_models":1,"limit":{"scope":"account","resets_at":"2026-12-12T00:00:00+00:00"}}
        ],"model":"local/qwen3-30b-a3b","provider":"custom:converge"}"""))
        val options = client().modelOptions()
        val req = server.takeRequest()
        assertEquals("/api/model/options?include_unconfigured=false", req.target)
        assertEquals(listOf("custom:converge", "openrouter"), options.providers.map { it.slug })
        assertEquals("local/qwen3-30b-a3b", options.model)
        assertTrue(options.providers.first().isCurrent)
    }

    @Test fun `a run carries the session's model and provider`() = runBlocking {
        server.enqueue(json("""{"run_id":"run_1","status":"started"}""", 202))
        client().startRun("s1", "Hi", "idem-1", RunModel("trip-planner", "custom:converge"))
        val body = server.takeRequest().body!!.utf8()
        assertTrue(body, "\"model\":\"trip-planner\"" in body && "\"provider\":\"custom:converge\"" in body)

        server.enqueue(json("""{"run_id":"run_2","status":"started"}""", 202))
        client().startRun("s1", "Hi", "idem-2")
        val plain = server.takeRequest().body!!.utf8()
        assertFalse(plain, "model" in plain)
    }

    @Test fun `photos go as one user message of text and image parts`() = runBlocking {
        server.enqueue(json("""{"run_id":"run_1","status":"started"}""", 202))
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2)
        client().startRun("s1", "What plant is this?", "idem-1", images = listOf(RunImage("image/jpeg", jpeg)))
        val body = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        val message = body["input"]!!.jsonArray.single().jsonObject
        assertEquals("user", message["role"]!!.jsonPrimitive.content)
        val parts = message["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals("text", parts[0]["type"]!!.jsonPrimitive.content)
        assertEquals("What plant is this?", parts[0]["text"]!!.jsonPrimitive.content)
        assertEquals("image_url", parts[1]["type"]!!.jsonPrimitive.content)
        val url = parts[1]["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content
        assertEquals("data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(jpeg), url)
        assertEquals("s1", body["session_id"]!!.jsonPrimitive.content)
    }

    @Test fun `a photo alone sends no empty text part`() = runBlocking {
        server.enqueue(json("""{"run_id":"run_1","status":"started"}""", 202))
        client().startRun("s1", "  ", "idem-1", images = listOf(RunImage("image/png", byteArrayOf(1))))
        val parts = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject["input"]!!
            .jsonArray.single().jsonObject["content"]!!.jsonArray
        assertEquals(listOf("image_url"), parts.map { it.jsonObject["type"]!!.jsonPrimitive.content })
    }

    @Test fun `only Hermes's image types and at most ten per message`() {
        assertThrows(IllegalArgumentException::class.java) { RunImage("image/heic", byteArrayOf(1)) }
        val eleven = List(11) { RunImage("image/png", byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { client().startRun("s1", "x", images = eleven) } }
    }

    @Test fun `saved photos are counted and their notes taken out of the text`() {
        val m = Json.decodeFromString(HermesMessage.serializer(), """{"role":"user","content":"Which plant?\n\n[Image attached at: /opt/data/cache/images/api_ab.jpg]\n[Image attached at: /opt/data/cache/images/api_cd.png]"}""")
        assertEquals(2, m.photoCount)
        assertEquals("Which plant?", m.photoText)
        val parts = Json.decodeFromString(HermesMessage.serializer(), """{"role":"user","content":[{"type":"text","text":"Look\n\n[Image attached at: /x.jpg]"},{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,AA=="}}]}""")
        assertEquals(1, parts.photoCount)
        assertEquals("Look", parts.photoText)
        assertEquals(0, Json.decodeFromString(HermesMessage.serializer(), """{"role":"user","content":"An [Image attached at: inline] mention"}""").photoCount)
    }

    @Test fun `the session model is saved on the server`() = runBlocking {
        server.enqueue(json("""{"object":"hermes.session.model_lock","session_id":"s1","runtime":{"model":"m","model_lock":"accepted"}}"""))
        client().setSessionModel("s1", RunModel("m", "openrouter"))
        val req = server.takeRequest()
        assertEquals("/api/sessions/s1/model", req.target)
        assertEquals("""{"model":"m","provider":"openrouter"}""", req.body!!.utf8())
    }

    @Test fun `jobs include paused ones and read their state`() = runBlocking {
        server.enqueue(json("""{"jobs":[
            {"id":"a1b2c3d4e5f6","name":"Ghent prices","prompt":"Check train prices","schedule_display":"0 8 * * *",
             "enabled":true,"state":"scheduled","next_run_at":"2026-12-12T08:00:00+01:00","last_run_at":null,
             "last_status":null,"deliver":"local","repeat":{"times":null,"completed":0},"live_execution":null},
            {"id":"0123456789ab","name":"Backups","enabled":false,"state":"paused","deliver":["telegram:42","local"],
             "last_status":"error","last_error":"disk full","live_execution":{"id":"x","status":"running"}}
        ]}"""))
        val jobs = client().jobs()
        assertEquals("/api/jobs?include_disabled=true", server.takeRequest().target)
        assertFalse(jobs[0].isPaused)
        assertFalse(jobs[0].isRunning)
        assertEquals(listOf("local"), jobs[0].deliverTargets)
        assertTrue(jobs[1].isPaused)
        assertTrue(jobs[1].isRunning)
        assertEquals(listOf("telegram:42", "local"), jobs[1].deliverTargets)
    }

    @Test fun `job actions and their errors`() = runBlocking {
        server.enqueue(json("""{"job":{"id":"a1b2c3d4e5f6","enabled":false,"state":"paused"}}"""))
        assertTrue(client().pauseJob("a1b2c3d4e5f6").isPaused)
        assertEquals("/api/jobs/a1b2c3d4e5f6/pause", server.takeRequest().target)

        server.enqueue(json("""{"ok":true}"""))
        client().deleteJob("a1b2c3d4e5f6")
        assertEquals("DELETE", server.takeRequest().method)

        server.enqueue(json("""{"error":"Cron module not available"}""", 501))
        try {
            client().jobs()
            fail("expected an error")
        } catch (e: WireError.Server) {
            assertEquals(501, e.status)
            assertEquals("Cron module not available", e.message)
        }
    }
}
