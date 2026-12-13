// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.data

import android.util.AtomicFile
import com.xblackbytesx.slopbuddy.protocol.hermes.RunModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The model you picked per Hermes session (decision 33), kept on the phone
 * because Hermes's `/v1/runs` takes the model per run and does not read the
 * session's saved choice. Only ids; nothing secret, no content. Sessions
 * without an entry use the agent's default.
 */
class SessionModels(dir: File) {
    private val file = AtomicFile(File(dir, "session-models.json"))
    private val mutex = Mutex()
    private var cache: Map<String, RunModel>? = null

    suspend fun get(agentId: String, sessionId: String): RunModel? = mutex.withLock { load()[key(agentId, sessionId)] }

    /** null clears the pick: the session goes back to the agent's default. */
    suspend fun set(agentId: String, sessionId: String, model: RunModel?) = mutex.withLock {
        val k = key(agentId, sessionId)
        val next = if (model == null) load() - k else load() + (k to model)
        write(next)
    }

    /** Every pick, keyed `agent/session`, for a backup (decision 39). */
    suspend fun all(): Map<String, RunModel> = mutex.withLock { load() }

    /** Picks from a backup; the backup's pick wins for the same session. */
    suspend fun putAll(picks: Map<String, RunModel>) = mutex.withLock { write(load() + picks) }

    suspend fun forgetAgent(agentId: String) = mutex.withLock {
        write(load().filterKeys { !it.startsWith("$agentId/") })
    }

    private suspend fun load(): Map<String, RunModel> = cache ?: withContext(Dispatchers.IO) {
        runCatching { json.decodeFromString(serializer, file.readFully().decodeToString()) }.getOrDefault(emptyMap())
    }.also { cache = it }

    private suspend fun write(map: Map<String, RunModel>) {
        withContext(Dispatchers.IO) {
            val out = file.startWrite()
            try {
                out.write(json.encodeToString(serializer, map).encodeToByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }
        cache = map
    }

    private fun key(agentId: String, sessionId: String) = "$agentId/$sessionId"

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val serializer = MapSerializer(String.serializer(), RunModel.serializer())
    }
}
