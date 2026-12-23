// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.openai

import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.protocol.WireError
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * An OpenAI-compatible server. [baseUrl] is the API base as its docs give
 * it, `/v1` included (`https://converge.example.org/v1`); nothing is added
 * or guessed (decision 20). [apiKey] null: a server without keys.
 */
class OpenAiEndpoint(val baseUrl: HttpUrl, val apiKey: String?) {
    override fun toString(): String = "OpenAiEndpoint($baseUrl)" // never the key
}

/**
 * Chat completions and the model list, the part of the OpenAI API every
 * gateway speaks (Converge, LiteLLM, llama.cpp, vLLM, Ollama, OpenRouter).
 */
class OpenAiClient(private val endpoint: OpenAiEndpoint, private val http: OkHttpClient) {
    // A gateway may be loading a model before the first byte (Converge allows
    // 600 s), and a slow model may pause between chunks. Stop is always there.
    private val streaming = http.newBuilder()
        .readTimeout(10, TimeUnit.MINUTES)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    suspend fun models(): List<ModelEntry> = withContext(Dispatchers.IO) {
        Wire.exchange(http.newCall(request("models").get().build())) {
            // A server that lists a model twice would otherwise show it twice.
            Wire.decode<ModelList>(it.body.string(), "that address answered, but not with a model list").data.distinctBy(ModelEntry::id)
        }
    }

    /**
     * Streams one answer. Usage is asked for (`include_usage`), so the last
     * events carry the token counts when the server supports it. Ends after
     * `[DONE]` or when the server closes the stream; a dropped connection
     * throws a [WireError].
     */
    fun chat(model: String, messages: List<ChatMessage>): Flow<ChatEvent> = Wire.events(
        call = {
            val request = ChatRequest(model, messages, stream = true, streamOptions = StreamOptions(includeUsage = true))
            streaming.newCall(request("chat/completions").header("Accept", "text/event-stream").post(jsonBody(request)).build())
        },
        isLast = { it.data.trim() == "[DONE]" },
    ).transform { frame -> for (event in parseChunk(frame.data)) emit(event) }

    /** One short answer without streaming (chat titles). */
    suspend fun complete(model: String, messages: List<ChatMessage>, maxTokens: Int): String = withContext(Dispatchers.IO) {
        val body = jsonBody(ChatRequest(model, messages, stream = false, maxTokens = maxTokens))
        Wire.exchange(http.newCall(request("chat/completions").post(body).build())) {
            Wire.decode<ChatChunk>(it.body.string(), "unexpected answer from chat/completions").choices.firstOrNull()?.message?.content.orEmpty()
        }
    }

    private fun jsonBody(request: ChatRequest) = Wire.json.encodeToString(ChatRequest.serializer(), request).toRequestBody(JSON)

    private fun request(path: String): Request.Builder {
        val url = endpoint.baseUrl.newBuilder().addPathSegments(path).build()
        return Request.Builder().url(url).apply {
            endpoint.apiKey?.let { header("Authorization", "Bearer $it") }
            header("Accept", "application/json")
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()

        /**
         * One `data:` payload to events. A gateway that fails mid-stream sends
         * `{"error": {...}}` as a chunk; that becomes a [WireError.Server].
         */
        fun parseChunk(data: String): List<ChatEvent> {
            val obj = try {
                Wire.json.parseToJsonElement(data) as? JsonObject
            } catch (e: IllegalArgumentException) {
                throw WireError.Protocol("unreadable stream chunk", e)
            } ?: throw WireError.Protocol("unreadable stream chunk")
            // Some gateways put `"error": null` in every healthy chunk.
            if ((obj["error"] ?: JsonNull) !is JsonNull) {
                val (code, message) = Wire.parseError(data)
                throw WireError.Server(200, code, message ?: "the server stopped with an error")
            }
            val chunk = try {
                Wire.json.decodeFromJsonElement(ChatChunk.serializer(), obj)
            } catch (e: IllegalArgumentException) {
                throw WireError.Protocol("unreadable stream chunk", e)
            }
            val out = ArrayList<ChatEvent>(3)
            chunk.choices.firstOrNull()?.let { choice ->
                val delta = choice.delta ?: choice.message
                delta?.thinking?.takeIf { it.isNotEmpty() }?.let { out += ChatEvent.Thinking(it) }
                delta?.content?.takeIf { it.isNotEmpty() }?.let { out += ChatEvent.Text(it) }
                choice.finishReason?.let { out += ChatEvent.Finished(it) }
            }
            chunk.usage?.let { out += ChatEvent.Tokens(it) }
            return out
        }
    }
}
