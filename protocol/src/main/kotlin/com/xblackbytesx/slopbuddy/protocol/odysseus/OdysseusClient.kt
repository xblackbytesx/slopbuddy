// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.odysseus

import com.xblackbytesx.slopbuddy.protocol.SseEvent
import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.agent.RunImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink

/** How this phone proves who it is (decision 43): one of the two, never both. */
sealed interface OdysseusCredential {
    /** An `ody_` token. Odysseus lets it use only part of what the account can do. */
    class Token(val value: String) : OdysseusCredential { override fun toString() = "Token" }
    /** The session of a sign-in, as its cookie carries it. */
    class SignIn(val value: String) : OdysseusCredential { override fun toString() = "SignIn" }
}

/** A fresh sign-in. [until] (ms since 1970) is null when the server doesn't say. */
class OdysseusSignedIn(val session: String, val until: Long?) {
    override fun toString() = "OdysseusSignedIn(until=$until)" // never the session
}

/** A run's stream, already open: its first reader takes it over. */
class OpenRun(val runId: String?, internal val call: Call, internal val response: Response) {
    fun close() = response.close()
}

/**
 * The routes of Odysseus's own web app, checked against v1.0.4 (decision 43,
 * "Odysseus API notes" in AGENTS.md). A run goes on when the phone drops the
 * stream; its events can be replayed from the start while it works.
 */
class OdysseusClient(private val baseUrl: HttpUrl, private val credential: OdysseusCredential?, private val http: OkHttpClient) {
    private val streaming = Wire.streamingClient(http)

    suspend fun authStatus(): OdysseusAuthStatus = get("/api/auth/status")

    suspend fun info(): OdysseusInfo = get("/api/companion/info")

    /** Trades a name, password and two-step code for a session. Nothing here keeps the password. */
    suspend fun signIn(username: String, password: String, code: String?): OdysseusSignedIn {
        val body = buildJsonObject {
            put("username", username)
            put("password", password)
            put("remember", true)
            if (code != null) put("totp_code", code)
        }
        val request = request("/api/auth/login").post(body.toString().toRequestBody(JSON)).build()
        return withContext(Dispatchers.IO) {
            Wire.exchange(http.newCall(request)) { response ->
                val cookie = response.headers("Set-Cookie").mapNotNull { Cookie.parse(request.url, it) }.lastOrNull { it.name == COOKIE && it.value.isNotEmpty() }
                    ?: throw WireError.Protocol("no session in the answer to a sign-in")
                OdysseusSignedIn(cookie.value, cookie.expiresAt.takeIf { cookie.persistent })
            }
        }
    }

    suspend fun signOut() { call<JsonElement>(request("/api/auth/logout").post(EMPTY).build()) }

    suspend fun sessions(): List<OdysseusSession> = get("/api/sessions")

    suspend fun createSession(endpointId: String, model: String): OdysseusCreated =
        post("/api/session", "endpoint_id" to endpointId, "model" to model)

    suspend fun renameSession(id: String, name: String) = patch(id, "name" to name)

    /** All three together, or Odysseus changes nothing. */
    suspend fun setSessionModel(id: String, model: String, endpoint: OdysseusEndpointModels) =
        patch(id, "model" to model, "endpoint_url" to endpoint.url.orEmpty(), "endpoint_id" to endpoint.id)

    suspend fun setImportant(id: String, important: Boolean) { post<JsonElement>("/api/session/${seg(id)}/important", "important" to important.toString()) }

    suspend fun archiveSession(id: String) { post<JsonElement>("/api/session/${seg(id)}/archive") }

    suspend fun deleteSession(id: String) { call<JsonElement>(request("/api/session/${seg(id)}").delete().build()) }

    /** The newest [limit] messages (100 at most), oldest first. */
    suspend fun history(id: String, limit: Int = 100): OdysseusHistory = get("/api/history/${seg(id)}", "limit" to limit.toString())

    suspend fun models(): OdysseusModels = get("/api/companion/models")

    suspend fun defaultChat(): OdysseusDefaultChat = get("/api/default-chat")

    /** Stores photos for one message and returns their ids, in order. */
    suspend fun upload(sessionId: String, images: List<RunImage>): List<String> {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("session_id", sessionId).apply {
            images.forEachIndexed { i, image ->
                addFormDataPart("files", "photo-${i + 1}.${image.mime.substringAfter('/')}", image.bytes.toRequestBody(image.mime.toMediaType()))
            }
        }.build()
        return call<OdysseusUploads>(request("/api/upload").post(body).build()).files.map { it.id }
    }

    /**
     * `POST /api/chat_stream`: starts a run, or answers an approval. Cancels
     * a run already working in that session. Sent once at most: OkHttp by
     * itself repeats a request whose connection drops, and here that would
     * be a second run.
     */
    suspend fun openRun(vararg fields: Pair<String, String>): OpenRun =
        open(streaming.newCall(stream("/api/chat_stream").post(Once(form(fields))).build()))

    /** The run working in a session now, from its first event. [WireError.NotFound] when none is. */
    suspend fun resumeRun(sessionId: String): OpenRun = open(resumeCall(sessionId))

    /**
     * Reads [opened], or else the run working in the session now. [onOpen]
     * gets that run's id, which can be another one than you expect.
     */
    fun events(sessionId: String, opened: OpenRun?, onOpen: (String?) -> Unit): Flow<SseEvent> = Wire.stream(
        call = { opened?.let { it.call to it.response } ?: (resumeCall(sessionId) to null) },
        onOpen = { onOpen(it.header(RUN_ID)) },
    ).catch { throw translate(it) }

    suspend fun isWorking(sessionId: String): Boolean =
        get<OdysseusStreamStatus>("/api/chat/stream_status/${seg(sessionId)}").status == "streaming"

    /** False when that exact run wasn't working anymore. */
    suspend fun stop(sessionId: String, runId: String): Boolean =
        call<OdysseusStopped>(request("/api/chat/stop/${seg(sessionId)}").header(RUN_ID, runId).post(EMPTY).build()).stopped

    /** Every scheduled task of the account, the built-in ones included. Not for tokens. */
    suspend fun tasks(): List<OdysseusTask> = get<OdysseusTasks>("/api/tasks", "include_last_run" to "true").tasks

    suspend fun pauseTask(id: String) { post<JsonElement>("/api/tasks/${seg(id)}/pause") }

    suspend fun resumeTask(id: String) { post<JsonElement>("/api/tasks/${seg(id)}/resume") }

    /** Sent once at most, as in [openRun]: a second one could run the task again. */
    suspend fun runTask(id: String) { call<JsonElement>(request("/api/tasks/${seg(id)}/run").post(Once(EMPTY)).build()) }

    suspend fun deleteTask(id: String) { call<JsonElement>(request("/api/tasks/${seg(id)}").delete().build()) }

    // -- plumbing -----------------------------------------------------------------------

    private fun resumeCall(sessionId: String): Call = streaming.newCall(stream("/api/chat/resume/${seg(sessionId)}").get().build())

    private suspend fun open(call: Call): OpenRun = translated { Wire.open(call) }.let { OpenRun(it.header(RUN_ID), call, it) }

    private fun request(path: String, vararg query: Pair<String, String>): Request.Builder {
        val url = baseUrl.newBuilder().addEncodedPathSegments(path.trimStart('/'))
        query.forEach { (k, v) -> url.addQueryParameter(k, v) }
        return Request.Builder().url(url.build()).header("Accept", "application/json").apply {
            when (credential) {
                is OdysseusCredential.Token -> header("Authorization", "Bearer ${credential.value}")
                is OdysseusCredential.SignIn -> header("Cookie", "$COOKIE=${credential.value}")
                null -> Unit
            }
        }
    }

    private fun stream(path: String) = request(path).header("Accept", "text/event-stream")

    private fun form(fields: Array<out Pair<String, String>>): RequestBody =
        FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()

    private class Once(private val body: RequestBody) : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }

    private suspend inline fun <reified T> get(path: String, vararg query: Pair<String, String>): T = call(request(path, *query).get().build())

    private suspend inline fun <reified T> post(path: String, vararg fields: Pair<String, String>): T = call(request(path).post(form(fields)).build())

    private suspend fun patch(id: String, vararg fields: Pair<String, String>) {
        call<JsonElement>(request("/api/session/${seg(id)}").patch(form(fields)).build())
    }

    private suspend inline fun <reified T> call(request: Request): T = translated {
        withContext(Dispatchers.IO) {
            Wire.exchange(http.newCall(request)) {
                Wire.decode<T>(it.body.string().ifBlank { "{}" }, "unexpected answer from ${request.url.encodedPath}")
            }
        }
    }

    private suspend inline fun <T> translated(block: suspend () -> T): T = try {
        block()
    } catch (e: WireError.Unauthorized) {
        throw translate(e)
    }

    /** 401 means the credential is no good; 403 that this account or token may not do this one thing. */
    private fun translate(e: Throwable): Throwable = when {
        e !is WireError.Unauthorized -> e
        e.status == 403 -> WireError.Server(403, null, e.message.orEmpty())
        credential is OdysseusCredential.SignIn -> WireError.SignedOut()
        else -> e
    }

    private fun seg(id: String): String = HttpUrl.Builder().scheme("https").host("x")
        .addPathSegment(id).build().encodedPath.removePrefix("/")

    private companion object {
        val JSON = "application/json".toMediaType()
        val EMPTY = ByteArray(0).toRequestBody()
        const val COOKIE = "odysseus_session"
        const val RUN_ID = "X-Odysseus-Run-Id"
    }
}
