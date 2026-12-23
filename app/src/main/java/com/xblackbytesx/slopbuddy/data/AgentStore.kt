// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.data

import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * One Hermes agent the person connected (decision 7). The key is stored
 * only sealed ([sealedKey], see SecretBox); everything else is plain.
 */
@Serializable
data class Agent(
    val id: String,
    val name: String,
    val baseUrl: String,
    val profile: String? = null,
    val sealedKey: String,
    val hue: Int,
    val createdAt: Long,
) {
    override fun toString(): String = "Agent($id, $name, $baseUrl, profile=$profile)" // never the sealed key
}

/**
 * The connected agents, in one small JSON file in `noBackupFilesDir`
 * written atomically. Reads happen once at start; every change rewrites
 * the file (a handful of entries).
 */
class AgentStore(dir: File, private val seal: (plain: String, aad: String) -> ByteArray) {
    private val file = JsonFile(File(dir, "agents.json"), ListSerializer(Agent.serializer()))
    private val mutex = Mutex()
    private val _agents = MutableStateFlow<List<Agent>?>(null)

    /** null until loaded. */
    val agents: StateFlow<List<Agent>?> = _agents.asStateFlow()

    suspend fun load() { mutex.withLock { loaded() } }

    /** Every change starts from what is on disk, so one made before [load] never drops the rest. */
    private suspend fun loaded(): List<Agent> = _agents.value ?: file.read().orEmpty().also { _agents.value = it }

    fun find(id: String): Agent? = _agents.value?.firstOrNull { it.id == id }

    suspend fun add(name: String, baseUrl: String, profile: String?, apiKey: String): Agent = mutex.withLock {
        val id = UUID.randomUUID().toString()
        val current = loaded()
        val agent = Agent(
            id = id,
            name = name,
            baseUrl = baseUrl,
            profile = profile,
            sealedKey = sealed(apiKey, id),
            hue = nextHue(current),
            createdAt = System.currentTimeMillis(),
        )
        write(current + agent)
        agent
    }

    /**
     * Puts agents back from a backup (decision 39): each key is sealed again
     * under this phone's Keystore, bound to its agent id. Same id replaces;
     * agents not in the backup stay.
     */
    suspend fun restore(items: List<Pair<Agent, String>>) = mutex.withLock {
        val sealed = items.map { (a, key) -> a.copy(sealedKey = sealed(key, a.id)) }
        val ids = sealed.map { it.id }.toSet()
        write(loaded().filterNot { it.id in ids } + sealed)
    }

    suspend fun rename(id: String, name: String) = mutex.withLock {
        write(loaded().map { if (it.id == id) it.copy(name = name) else it })
    }

    suspend fun remove(id: String) = mutex.withLock {
        write(loaded().filterNot { it.id == id })
    }

    private suspend fun write(list: List<Agent>) {
        file.write(list)
        _agents.value = list
    }

    /** Off the main thread: the first key of a new phone can take its security chip seconds. */
    private suspend fun sealed(key: String, id: String): String =
        withContext(Dispatchers.IO) { Base64.getEncoder().encodeToString(seal(key, id)) }

    /** The least used portrait hue, so agents look different from each other. */
    private fun nextHue(current: List<Agent>): Int {
        val counts = IntArray(HUES) { hue -> current.count { it.hue == hue } }
        return counts.indices.minBy { counts[it] }
    }

    companion object {
        const val HUES = 6
    }
}
