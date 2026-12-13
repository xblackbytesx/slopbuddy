package com.xblackbytesx.slopbuddy.protocol.hermes

import com.xblackbytesx.slopbuddy.protocol.SseReader
import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.protocol.WireError
import java.io.IOException
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Where one Hermes agent lives. [profile] selects a multiplexed profile
 * (`/p/<profile>/...`); null is the default profile.
 */
class HermesEndpoint(val baseUrl: HttpUrl, val apiKey: String, val profile: String? = null) {
    override fun toString(): String = "HermesEndpoint($baseUrl, profile=$profile)" // never the key
}

/**
 * Hermes Agent's native API (decision 7): sessions live on the server,
 * every turn is a run on /v1/runs, and its events are read from a
 * resumable SSE stream. A run keeps going when the stream drops, so
 * leaving the app never interrupts the agent.
 */
class HermesClient(
    private val endpoint: HermesEndpoint,
    http: OkHttpClient,
) {
    private val http = http
    private val streaming = Wire.streamingClient(http)

    suspend fun health(): HermesHealth = get("/health", auth = false)

    suspend fun capabilities(): HermesCapabilities = get("/v1/capabilities")

    suspend fun sessions(limit: Int = 50, offset: Int = 0): HermesSessionPage =
        get("/api/sessions", "limit" to limit.toString(), "offset" to offset.toString())

    suspend fun session(id: String): HermesSession =
        get<HermesSessionEnvelope>("/api/sessions/${seg(id)}").session

    suspend fun createSession(title: String? = null): HermesSession {
        val body = buildJsonObject { if (title != null) put("title", title) }
        return send<HermesSessionEnvelope>("POST", "/api/sessions", body).session
    }

    suspend fun updateSession(
        id: String,
        title: String? = null,
        pinned: Boolean? = null,
        archived: Boolean? = null,
    ): HermesSession {
        val body = buildJsonObject {
            if (title != null) put("title", title)
            if (pinned != null) put("pinned", pinned)
            if (archived != null) put("archived", archived)
        }
        return send<HermesSessionEnvelope>("PATCH", "/api/sessions/${seg(id)}", body).session
    }

    suspend fun deleteSession(id: String) {
        send<JsonObject>("DELETE", "/api/sessions/${seg(id)}", null)
    }

    /** The newest [limit] messages of a session, oldest first. */
    suspend fun messages(sessionId: String, limit: Int = 200): HermesMessagePage =
        get("/api/sessions/${seg(sessionId)}/messages", "order" to "latest", "limit" to limit.toString(), "tool_preview_chars" to "400")

    /**
     * Starts one turn. [idempotencyKey] makes a retry after a dropped
     * connection return the same run instead of starting a second one.
     */
    /**
     * Starts a run. [model]: this session's chosen model (decision 33); Hermes
     * applies it per run, as `/v1/runs` does not read a session's saved model.
     */
    suspend fun startRun(
        sessionId: String,
        input: String,
        idempotencyKey: String = UUID.randomUUID().toString(),
        model: RunModel? = null,
        images: List<RunImage> = emptyList(),
    ): RunAccepted {
        require(images.size <= RunImage.MAX_PER_MESSAGE) { "at most ${RunImage.MAX_PER_MESSAGE} photos" }
        val body = buildJsonObject {
            // Text alone stays a plain string. With photos, one user message of
            // parts: Hermes stores each image and lets the agent see it (decision 37).
            if (images.isEmpty()) put("input", input) else put("input", buildJsonArray {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        if (input.isNotBlank()) addJsonObject { put("type", "text"); put("text", input) }
                        images.forEach { image ->
                            addJsonObject {
                                put("type", "image_url")
                                putJsonObject("image_url") {
                                    put("url", "data:${image.mime};base64," + Base64.getEncoder().encodeToString(image.bytes))
                                }
                            }
                        }
                    }
                }
            })
            put("session_id", sessionId)
            if (model != null) {
                put("model", model.model)
                model.provider?.let { put("provider", it) }
            }
        }
        return send("POST", "/v1/runs", body, headers = mapOf("Idempotency-Key" to idempotencyKey))
    }

    /** The models the agent can use, per configured provider (decision 33). */
    suspend fun modelOptions(): ModelOptions = get("/api/model/options", "include_unconfigured" to "false")

    /**
     * Saves [model] on the session on the server, so Hermes's own apps show
     * the same choice. Runs still need it per request (see [startRun]).
     */
    suspend fun setSessionModel(sessionId: String, model: RunModel) {
        send<JsonObject>("POST", "/api/sessions/${seg(sessionId)}/model", buildJsonObject {
            put("model", model.model)
            model.provider?.let { put("provider", it) }
        })
    }

    /** Scheduled jobs, paused ones included (decision 34). */
    suspend fun jobs(): List<HermesJob> = get<HermesJobList>("/api/jobs", "include_disabled" to "true").jobs

    suspend fun pauseJob(id: String): HermesJob = send<HermesJobEnvelope>("POST", "/api/jobs/${seg(id)}/pause", buildJsonObject {}).job
    suspend fun resumeJob(id: String): HermesJob = send<HermesJobEnvelope>("POST", "/api/jobs/${seg(id)}/resume", buildJsonObject {}).job
    suspend fun runJob(id: String): HermesJob = send<HermesJobEnvelope>("POST", "/api/jobs/${seg(id)}/run", buildJsonObject {}).job
    suspend fun deleteJob(id: String) {
        send<JsonObject>("DELETE", "/api/jobs/${seg(id)}", null)
    }

    suspend fun runStatus(runId: String): RunStatus = get("/v1/runs/${seg(runId)}")

    /**
     * The run's events from after [afterSeq] (null: from the start). Ends
     * when the server closes the stream (the run finished) and throws a
     * [WireError] when the connection drops; resume with the last seq seen.
     */
    fun runEvents(runId: String, afterSeq: Long?): Flow<RunEvent> = flow {
        val request = request("/v1/runs/${seg(runId)}/events").get()
            .header("Accept", "text/event-stream")
            .apply { if (afterSeq != null) header("Last-Event-ID", afterSeq.toString()) }
            .build()
        val call = streaming.newCall(request)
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
                    RunEvents.parse(frame)?.let { event -> emit(event) }
                }
            }
        } finally {
            handle.dispose()
        }
    }.flowOn(Dispatchers.IO)

    suspend fun respondToApproval(runId: String, choice: ApprovalChoice, requestId: String?) {
        val body = buildJsonObject {
            put("choice", choice.wire)
            if (requestId != null) put("request_id", requestId)
        }
        send<JsonObject>("POST", "/v1/runs/${seg(runId)}/approval", body)
    }

    suspend fun stop(runId: String) {
        send<JsonObject>("POST", "/v1/runs/${seg(runId)}/stop", JsonObject(emptyMap()))
    }

    /** Adds a message to a run that is still working ("also check the tests"). */
    suspend fun steer(runId: String, text: String) {
        send<JsonObject>("POST", "/v1/runs/${seg(runId)}/steer", buildJsonObject { put("input", text) })
    }

    // -- plumbing -----------------------------------------------------------------------

    private fun url(path: String, query: Array<out Pair<String, String>> = emptyArray()): HttpUrl {
        val b = endpoint.baseUrl.newBuilder()
        endpoint.profile?.let { b.addPathSegment("p").addPathSegment(it) }
        b.addEncodedPathSegments(path.trimStart('/'))
        query.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return b.build()
    }

    private fun request(path: String, vararg query: Pair<String, String>, auth: Boolean = true): Request.Builder =
        Request.Builder().url(url(path, query)).apply {
            if (auth) header("Authorization", "Bearer ${endpoint.apiKey}")
            header("Accept", "application/json")
        }

    private suspend inline fun <reified T> get(path: String, vararg query: Pair<String, String>, auth: Boolean = true): T =
        call(request(path, *query, auth = auth).get().build())

    private suspend inline fun <reified T> send(
        method: String,
        path: String,
        body: JsonObject?,
        headers: Map<String, String> = emptyMap(),
    ): T {
        val requestBody = body?.toString()?.toRequestBody(JSON)
        val builder = request(path).method(method, requestBody)
        headers.forEach { (k, v) -> builder.header(k, v) }
        return call(builder.build())
    }

    private suspend inline fun <reified T> call(request: Request): T = withContext(Dispatchers.IO) {
        val response = execute { http.newCall(request).execute() }
        if (!response.isSuccessful) throw Wire.errorFor(response)
        val text = response.use { it.body.string() }
        try {
            Wire.json.decodeFromString<T>(text.ifBlank { "{}" })
        } catch (e: IllegalArgumentException) {
            throw WireError.Protocol("unexpected answer from ${request.url.encodedPath}", e)
        }
    }

    private inline fun execute(block: () -> Response): Response = try {
        block()
    } catch (e: IOException) {
        throw e as? WireError ?: WireError.Unreachable(e)
    }

    private fun seg(id: String): String = okhttp3.HttpUrl.Builder().scheme("https").host("x")
        .addPathSegment(id).build().encodedPath.removePrefix("/")

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}
