// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest

/**
 * A Converge gateway in miniature: `/v1/models` with personas and context
 * windows, and `/v1/chat/completions` that streams an answer with
 * reasoning and usage, or (not streaming) returns a short title.
 * The model "slow" streams forever, a word at a time, for stopping.
 * The model "broken" fails mid-answer with an error chunk.
 * The model "silent" takes the request and says nothing for a minute.
 */
class FakeConverge(private val key: String = "converge-key") : Dispatcher() {
    /** Request bodies of every chat completion, in order. */
    val requests = CopyOnWriteArrayList<String>()

    override fun dispatch(request: RecordedRequest): MockResponse {
        if (request.headers["Authorization"] != "Bearer $key") {
            return json("""{"error":{"message":"Invalid API key","type":"invalid_request_error","code":"invalid_api_key"}}""", 401)
        }
        return when (request.url.encodedPath) {
            "/v1/models" -> json(MODELS)
            "/v1/chat/completions" -> {
                val body = request.body?.utf8().orEmpty()
                requests += body
                when {
                    "\"stream\":false" in body || "\"stream\"" !in body -> json(TITLE)
                    "\"model\":\"slow\"" in body -> slow()
                    "\"model\":\"silent\"" in body -> sse(ANSWER).newBuilder().headersDelay(60, TimeUnit.SECONDS).build()
                    "\"model\":\"broken\"" in body -> sse(BROKEN)
                    else -> sse(ANSWER)
                }
            }
            else -> json("""{"error":{"message":"not found"}}""", 404)
        }
    }

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun sse(body: String) =
        MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(body).build()

    private fun slow(): MockResponse {
        val words = (1..400).joinToString("") { "data: " + chunk("word$it ") + "\n\n" }
        return MockResponse.Builder()
            .addHeader("Content-Type", "text/event-stream")
            .body(words)
            .throttleBody(80, 100, TimeUnit.MILLISECONDS)
            .build()
    }

    companion object {
        const val MODELS = """{"object":"list","data":[
            {"id":"trip-planner","object":"model","owned_by":"persona","context_length":131072,
             "converge":{"kind":"persona","title":"Trip planner","description":"Plans train trips and weekends away"}},
            {"id":"sous-chef","object":"model","owned_by":"persona","context_length":32768,
             "converge":{"kind":"persona","title":"Sous-chef","description":"Cooks with what is in the fridge"}},
            {"id":"local/qwen3-30b-a3b","object":"model","owned_by":"converge","context_length":40960,"converge":{"kind":"model"}},
            {"id":"slow","object":"model","owned_by":"converge","context_length":8192,"converge":{"kind":"model"}},
            {"id":"broken","object":"model","owned_by":"converge","converge":{"kind":"model"}}
        ]}"""

        fun chunk(text: String) = """{"choices":[{"index":0,"delta":{"content":${quote(text)}}}]}"""

        private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

        val ANSWER_TEXT = "The cheapest trains to **Ghent** are usually about three weeks ahead.\n\n" +
            "- Saturday 09:14 from Brussels-Midi, 32 minutes\n- Back Sunday on the 15:12\n\nShall I check the hotels near the Korenmarkt?"

        val ANSWER = buildString {
            append("data: {\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"reasoning_content\":\"They want a weekend, so Saturday out and Sunday back. \"}}]}\n\n")
            append("data: {\"choices\":[{\"index\":0,\"delta\":{\"reasoning_content\":\"Prices drop about three weeks ahead.\"}}]}\n\n")
            ANSWER_TEXT.chunked(18).forEach { append("data: ").append(chunk(it)).append("\n\n") }
            append("data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n")
            append("data: {\"choices\":[],\"usage\":{\"prompt_tokens\":50000,\"completion_tokens\":2000,\"total_tokens\":52000}}\n\n")
            append("data: [DONE]\n\n")
        }

        val BROKEN = "data: " + chunk("Let me think about") + "\n\n" +
            "data: {\"error\":{\"message\":\"Upstream model crashed\",\"code\":\"upstream_error\"}}\n\n"

        const val TITLE = """{"choices":[{"index":0,"message":{"role":"assistant","content":"<think>short</think>\"Weekend trains to Ghent.\""},"finish_reason":"stop"}]}"""
    }
}
