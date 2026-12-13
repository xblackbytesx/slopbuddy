// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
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

    /** Maps a non-2xx response (body not yet read) to a [WireError] and closes it. */
    fun errorFor(response: Response): WireError = response.use {
        val text = runCatching { it.body.string().take(4096) }.getOrDefault("")
        val (code, message) = parseError(text)
        val msg = message ?: "HTTP ${it.code}"
        when (it.code) {
            301, 302, 303, 307, 308 -> WireError.Redirected(it.header("Location"))
            401, 403 -> WireError.Unauthorized(it.code, msg)
            404 -> WireError.NotFound(msg)
            else -> WireError.Server(it.code, code, msg)
        }
    }

    /** `{"error": {"message", "code"}}` (OpenAI and Hermes) or `{"detail": ...}`. */
    internal fun parseError(text: String): Pair<String?, String?> = runCatching {
        val obj = json.parseToJsonElement(text) as JsonObject
        val err = obj["error"]
        if (err is JsonObject) {
            err["code"]?.jsonPrimitive?.contentOrNull to err["message"]?.jsonPrimitive?.contentOrNull
        } else {
            null to (err?.jsonPrimitive?.contentOrNull ?: obj["detail"]?.jsonPrimitive?.contentOrNull)
        }
    }.getOrDefault(null to null)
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
