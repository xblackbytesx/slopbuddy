// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol

import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/** Everything that can go wrong on the wire, in words the UI can map to a sentence. */
sealed class WireError(message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** No route, DNS failure, timeout, TLS failure. */
    class Unreachable(cause: Throwable) : WireError(cause.message ?: cause.javaClass.simpleName, cause)
    /** 401/403: the key is wrong, revoked or missing. */
    class Unauthorized(val status: Int, message: String) : WireError(message)
    class NotFound(message: String) : WireError(message)
    /** A sign-in ended: it ran out, or it was ended on the server (decision 43). */
    class SignedOut : WireError("signed out")
    /** The connection dropped and nobody can tell whether the server got the message. */
    class Unsure(cause: Throwable) : WireError("no answer to a send", cause)
    /** The server answered but refused or failed; [code] is the server's machine-readable code. */
    class Server(val status: Int, val code: String?, message: String) : WireError(message)
    /** The server redirected; SlopBuddy never follows redirects with a key (decision 9). */
    class Redirected(val location: String?) : WireError("redirected to ${location ?: "?"}")
    /** Plain http reached a public address. */
    class CleartextRefused(val host: String) : WireError("plain http to a public address: $host")
    /** The answer did not look like the API we expected. */
    class Protocol(message: String, cause: Throwable? = null) : WireError(message, cause)
}

object Wire {
    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
        isLenient = false
    }

    /**
     * One client for the whole app. Callers derive per-use clients with
     * [OkHttpClient.newBuilder], which shares the pool and dispatcher.
     */
    fun baseClient(): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .addNetworkInterceptor(CleartextGuard)
        .build()

    /** SSE: the server sends a keepalive every 10 s, so 45 s of silence is a dead stream. */
    fun streamingClient(base: OkHttpClient): OkHttpClient = base.newBuilder()
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    /**
     * Runs [call] and hands a successful answer to [read]; every failure is
     * a [WireError]. Blocks, so call it on [Dispatchers.IO].
     *
     * Cancelling closes the socket at once. A blocked read doesn't notice
     * cancellation by itself: without this, stopping an answer whose model is
     * still loading would hang until the read timeout.
     */
    suspend fun <T> exchange(call: Call, read: suspend (Response) -> T): T = exchange(call, null, read)

    /** Sends [call] and hands back the open answer, for a stream that is read later with [events]. */
    suspend fun open(call: Call): Response = withContext(Dispatchers.IO) {
        try {
            call.execute().also { response ->
                if (!response.isSuccessful) response.use { throw errorFor(it) }
            }
        } catch (e: IOException) {
            throw e as? WireError ?: WireError.Unreachable(e)
        }
    }

    private suspend fun <T> exchange(call: Call, opened: Response?, read: suspend (Response) -> T): T = coroutineScope {
        val open = AtomicBoolean(true)
        val hangUp = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (open.get()) call.cancel()
            }
        }
        try {
            (opened ?: call.execute()).use { response ->
                if (!response.isSuccessful) throw errorFor(response)
                read(response)
            }
        } catch (e: IOException) {
            // Closed by the cancellation above: that is a cancellation, not a network problem.
            ensureActive()
            throw e as? WireError ?: WireError.Unreachable(e)
        } finally {
            open.set(false)
            hangUp.cancel()
        }
    }

    /**
     * The server-sent events of [call], started on collection. Ends after
     * the event [isLast] picks or when the server closes the stream; a
     * dropped connection throws a [WireError]. [onOpen] runs once the server
     * has accepted the stream, before the first event.
     */
    fun events(call: () -> Call, onOpen: () -> Unit = {}, isLast: (SseEvent) -> Boolean = { false }): Flow<SseEvent> =
        stream({ call() to null }, { onOpen() }, isLast)

    /** As [events], for a [call] that may come with an answer already open (see [open]). [onOpen] gets the answer. */
    fun stream(call: () -> Pair<Call, Response?>, onOpen: (Response) -> Unit, isLast: (SseEvent) -> Boolean = { false }): Flow<SseEvent> = flow {
        val (request, opened) = call()
        exchange(request, opened) { response ->
            onOpen(response)
            val reader = SseReader(response.body.source())
            while (true) {
                val event = reader.next() ?: break
                if (isLast(event)) break
                emit(event)
            }
        }
    }.flowOn(Dispatchers.IO)

    /** Decodes an answer; anything of another shape is a [WireError.Protocol] saying [problem]. */
    inline fun <reified T> decode(text: String, problem: String): T = try {
        json.decodeFromString<T>(text)
    } catch (e: IllegalArgumentException) {
        throw WireError.Protocol(problem, e)
    }

    /** Maps a non-2xx response (body not yet read) to a [WireError]. */
    private fun errorFor(response: Response): WireError {
        val text = runCatching { response.peekBody(MAX_ERROR_BYTES).string() }.getOrDefault("")
        val (code, message) = parseError(text)
        val msg = message ?: "HTTP ${response.code}"
        return when (response.code) {
            301, 302, 303, 307, 308 -> WireError.Redirected(response.header("Location"))
            401, 403 -> WireError.Unauthorized(response.code, msg)
            404 -> WireError.NotFound(msg)
            else -> WireError.Server(response.code, code, msg)
        }
    }

    /**
     * `{"error": {"message", "code"}}` (OpenAI and Hermes), `{"error": "..."}`,
     * or Odysseus's `{"error": code, "message"}`, on its own or as `{"detail": ...}`.
     */
    internal fun parseError(text: String): Pair<String?, String?> = runCatching {
        val whole = json.parseToJsonElement(text) as JsonObject
        val obj = whole["detail"] as? JsonObject ?: whole
        val err = obj["error"]
        if (err is JsonObject) {
            err.text("code") to err.text("message")
        } else {
            val message = obj.text("message")
            if (message != null) obj.text("error") to message else null to (obj.text("error") ?: obj.text("detail"))
        }
    }.getOrDefault(null to null)

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private const val MAX_ERROR_BYTES = 64L * 1024
}

/**
 * Network interceptor: a plain-http request may only leave over a socket to
 * a local or VPN address. Runs after DNS, on the address actually connected,
 * so a local-looking name that resolves to a public address is refused
 * before the request (and its key) is written.
 */
object CleartextGuard : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!request.url.isHttps) {
            val address = chain.connection()?.route()?.socketAddress?.address
            if (address == null || !AddressPolicy.isLocalAddress(address)) {
                throw WireError.CleartextRefused(request.url.host)
            }
        }
        return chain.proceed(request)
    }
}
