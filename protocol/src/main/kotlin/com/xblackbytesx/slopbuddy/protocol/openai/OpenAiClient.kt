// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.openai

import com.xblackbytesx.slopbuddy.protocol.SseReader
import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.protocol.WireError
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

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
        val response = execute { http.newCall(request("models").get().build()).execute() }
        if (!response.isSuccessful) throw Wire.errorFor(response)
        val text = response.use { it.body.string() }
        try {
            Wire.json.decodeFromString<ModelList>(text).data
        } catch (e: IllegalArgumentException) {
            throw WireError.Protocol("that address answered, but not with a model list", e)
        }
    }

    /**
     * Streams one answer. Usage is asked for (`include_usage`), so the last
     * events carry the token counts when the server supports it. Ends after
     * `[DONE]` or when the server closes the stream; a dropped connection
     * throws a [WireError].
     */
    fun chat(model: String, messages: List<ChatMessage>): Flow<ChatEvent> = flow {
        val body = Wire.json.encodeToString(
            ChatRequest.serializer(),
            ChatRequest(model, messages, stream = true, streamOptions = StreamOptions(includeUsage = true)),
        )
        val call = streaming.newCall(
            request("chat/completions").header("Accept", "text/event-stream").post(body.toRequestBody(JSON)).build(),
        )
        val handle = currentCoroutineContext().job.invokeOnCompletion { call.cancel() }
        try {
            val response = execute { call.execute() }
            if (!response.isSuccessful) throw Wire.errorFor(response)
            response.use {
                val reader = SseReader(it.body.source())
                while (true) {
                    val frame = try {
                        reader.next()
                    } catch (e: IOException) {
                        throw e as? WireError ?: WireError.Unreachable(e)
                    } ?: break
                    if (frame.data.trim() == "[DONE]") break
                    for (event in parseChunk(frame.data)) emit(event)
                }
            }
        } finally {
            handle.dispose()
        }
    }.flowOn(Dispatchers.IO)

    /** One short answer without streaming (chat titles). */
    suspend fun complete(model: String, messages: List<ChatMessage>, maxTokens: Int): String = withContext(Dispatchers.IO) {
        val body = Wire.json.encodeToString(ChatRequest.serializer(), ChatRequest(model, messages, stream = false, maxTokens = maxTokens))
        val response = execute { http.newCall(request("chat/completions").post(body.toRequestBody(JSON)).build()).execute() }
        if (!response.isSuccessful) throw Wire.errorFor(response)
        val text = response.use { it.body.string() }
        val chunk = try {
            Wire.json.decodeFromString<ChatChunk>(text)
        } catch (e: IllegalArgumentException) {
            throw WireError.Protocol("unexpected answer from chat/completions", e)
        }
        chunk.choices.firstOrNull()?.message?.content.orEmpty()
    }

    private fun request(path: String): Request.Builder {
        val url = endpoint.baseUrl.newBuilder().addPathSegments(path).build()
        return Request.Builder().url(url).apply {
            endpoint.apiKey?.let { header("Authorization", "Bearer $it") }
            header("Accept", "application/json")
        }
    }

    private inline fun execute(block: () -> Response): Response = try {
        block()
    } catch (e: IOException) {
        throw e as? WireError ?: WireError.Unreachable(e)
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
            if ("error" in obj) {
                val (code, message) = Wire.parseError(data)
                throw WireError.Server(200, code, message ?: "the server stopped with an error")
            }
            val chunk = Wire.json.decodeFromJsonElement(ChatChunk.serializer(), obj)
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
