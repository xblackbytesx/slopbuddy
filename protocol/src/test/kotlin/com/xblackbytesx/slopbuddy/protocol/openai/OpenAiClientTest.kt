// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.openai

import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.protocol.WireError
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class OpenAiClientTest {
    private val server = MockWebServer()

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun client(key: String? = "k") = OpenAiClient(OpenAiEndpoint(server.url("/v1/"), key), Wire.baseClient())

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    @Test fun `models carry converge personas and context windows`() = runTest {
        server.enqueue(
            json(
                """{"object":"list","data":[
                {"id":"local/smart","object":"model","owned_by":"llama-swap","context_length":32768,"converge":{"kind":"model"}},
                {"id":"chef","object":"model","owned_by":"persona","context_length":32768,"converge":{"kind":"persona","title":"Chef","description":"Cooks with what you have"}},
                {"id":"gpt-x","object":"model","owned_by":"openai"}]}""",
            ),
        )
        val models = client().models()
        assertEquals(listOf("local/smart", "chef", "gpt-x"), models.map { it.id })
        assertTrue(models[1].isPersona)
        assertEquals("Chef", models[1].converge?.title)
        assertNull(models[2].contextLength)
        val request = server.takeRequest()
        assertEquals("/v1/models", request.url.encodedPath)
        assertEquals("Bearer k", request.headers["Authorization"])
    }

    @Test fun `a null error in a chunk is not an error, and an odd chunk is a protocol error`() = runTest {
        server.enqueue(sse("data: {\"error\":null,\"choices\":[{\"delta\":{\"content\":\"Hi\"}}]}\n\ndata: [DONE]\n\n"))
        assertEquals(listOf(ChatEvent.Text("Hi")), client().chat("m", emptyList()).toList())
        server.enqueue(sse("data: {\"choices\":\"none\"}\n\n"))
        val error = runCatching { client().chat("m", emptyList()).toList() }.exceptionOrNull()
        assertTrue("$error", error is WireError.Protocol)
    }

    private fun sse(body: String) = MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(body).build()

    @Test fun `no key means no authorization header`() = runTest {
        server.enqueue(json("""{"data":[]}"""))
        client(key = null).models()
        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test fun `a stream yields thinking, text, finish and usage`() = runTest {
        val sse = buildString {
            append(": keep-alive\n\n")
            append("data: {\"choices\":[{\"delta\":{\"role\":\"assistant\",\"reasoning_content\":\"Hmm.\"}}]}\n\n")
            append("data: {\"choices\":[{\"delta\":{\"content\":\"Hel\"}}]}\n\n")
            append("data: {\"choices\":[{\"delta\":{\"content\":\"lo\"},\"finish_reason\":\"stop\"}]}\n\n")
            append("data: {\"choices\":[],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":3,\"total_tokens\":15}}\n\n")
            append("data: [DONE]\n\n")
        }
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(sse).build())
        val events = client().chat("m", listOf(ChatMessage(ChatMessage.USER, "Hi"))).toList()
        assertEquals(
            listOf(
                ChatEvent.Thinking("Hmm."),
                ChatEvent.Text("Hel"),
                ChatEvent.Text("lo"),
                ChatEvent.Finished("stop"),
                ChatEvent.Tokens(Usage(12, 3, 15)),
            ),
            events,
        )
        val body = server.takeRequest().body!!.utf8()
        assertTrue(body.contains("\"stream\":true"))
        assertTrue(body.contains("\"include_usage\":true"))
        assertFalse(body.contains("max_tokens"))
    }

    @Test fun `an error chunk mid-stream fails the answer`() = runTest {
        val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"Hi\"}}]}\n\ndata: {\"error\":{\"message\":\"upstream went away\"}}\n\n"
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(sse).build())
        try {
            client().chat("m", emptyList()).toList()
            fail("expected an error")
        } catch (e: WireError.Server) {
            assertEquals("upstream went away", e.message)
        }
    }

    @Test fun `refusals map to wire errors`() = runTest {
        server.enqueue(json("""{"error":{"message":"Invalid key","type":"auth"}}""", 401))
        try {
            client().models()
            fail("expected an error")
        } catch (e: WireError.Unauthorized) {
            assertEquals("Invalid key", e.message)
        }
    }

    @Test fun `a short completion returns the message text`() = runTest {
        server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":"Weekend in Ghent"},"finish_reason":"stop"}]}"""))
        assertEquals("Weekend in Ghent", client().complete("m", emptyList(), maxTokens = 40))
        val body = server.takeRequest().body!!.utf8()
        assertTrue(body.contains("\"stream\":false"))
        assertTrue(body.contains("\"max_tokens\":40"))
    }

    @Test fun `inline think tags fold away, also while streaming`() {
        assertEquals(Split("Plan it.", "Answer"), ThinkTags.split("<think>Plan it.</think>\n\nAnswer"))
        assertEquals(Split("Still plann", ""), ThinkTags.split("<think>Still plann"))
        assertEquals(Split(null, ""), ThinkTags.split("<thi"))
        assertEquals(Split(null, "Plain answer"), ThinkTags.split("Plain answer"))
        assertEquals(Split(null, "a <think> in the middle"), ThinkTags.split("a <think> in the middle"))
    }

    /** Decision 38: photos become image parts; a message without stays a plain string. */
    @Test fun `photos go as image parts and plain messages stay strings`() {
        val photo = com.xblackbytesx.slopbuddy.protocol.hermes.RunImage("image/png", byteArrayOf(1, 2, 3))
        val body = Wire.json.encodeToString(
            ChatRequest.serializer(),
            ChatRequest(
                "m",
                listOf(
                    ChatMessage(ChatMessage.USER, "Which plant?", listOf(photo)),
                    ChatMessage(ChatMessage.ASSISTANT, "A pothos."),
                    ChatMessage(ChatMessage.USER, "", listOf(photo)),
                ),
                stream = true,
            ),
        )
        assertTrue(body, body.contains("""{"role":"user","content":[{"type":"text","text":"Which plant?"},{"type":"image_url","image_url":{"url":"data:image/png;base64,AQID"}}]}"""))
        assertTrue(body, body.contains("""{"role":"assistant","content":"A pothos."}"""))
        assertTrue("no empty text part", body.contains("""{"role":"user","content":[{"type":"image_url","""))
    }
}
