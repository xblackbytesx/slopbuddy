// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.data

import com.xblackbytesx.slopbuddy.protocol.hermes.RunModel
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * The model you picked per Hermes session (decision 33), kept on the phone
 * because Hermes's `/v1/runs` takes the model per run and does not read the
 * session's saved choice. Only ids; nothing secret, no content. Sessions
 * without an entry use the agent's default.
 */
class SessionModels(dir: File) {
    private val file = JsonFile(File(dir, "session-models.json"), MapSerializer(String.serializer(), RunModel.serializer()))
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

    private suspend fun load(): Map<String, RunModel> = cache ?: file.read().orEmpty().also { cache = it }

    private suspend fun write(map: Map<String, RunModel>) {
        file.write(map)
        cache = map
    }

    private fun key(agentId: String, sessionId: String) = "$agentId/$sessionId"
}
