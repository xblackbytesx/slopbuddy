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

/** Which server an agent lives on: declared when it is connected, never guessed (decision 43). Saved by name. */
enum class AgentKind { HERMES, ODYSSEUS }

/** A sign-in instead of a key (decision 43). [until]: when it runs out (ms since 1970). */
@Serializable
data class SignIn(val username: String, val until: Long)

/**
 * One agent the person connected (decisions 7 and 43). The key is stored
 * only sealed ([sealedKey], see SecretBox); everything else is plain. With
 * a [signIn] the sealed key is that sign-in's session, or empty when the
 * agent came from a backup and has to be signed in to.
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
    /** Agents saved before decision 43 have no kind: they are Hermes. */
    val kind: AgentKind = AgentKind.HERMES,
    val signIn: SignIn? = null,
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

    suspend fun add(
        name: String, baseUrl: String, profile: String?, apiKey: String,
        kind: AgentKind = AgentKind.HERMES, signIn: SignIn? = null,
    ): Agent = mutex.withLock {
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
            kind = kind,
            signIn = signIn,
        )
        write(current + agent)
        agent
    }

    /**
     * Puts agents back from a backup (decision 39): each key is sealed again
     * under this phone's Keystore, bound to its agent id. Same id replaces;
     * agents not in the backup stay. One that was signed in comes without its
     * session (decision 43); the sign-in this phone already has is kept.
     */
    suspend fun restore(items: List<Pair<Agent, String>>) = mutex.withLock {
        val current = loaded()
        val sealed = items.map { (a, key) ->
            val here = current.firstOrNull { it.id == a.id && it.baseUrl == a.baseUrl && it.signIn?.username == a.signIn?.username }
            if (a.signIn == null) a.copy(sealedKey = sealed(key, a.id))
            else a.copy(sealedKey = here?.sealedKey.orEmpty(), signIn = here?.signIn ?: a.signIn)
        }
        val ids = sealed.map { it.id }.toSet()
        write(current.filterNot { it.id in ids } + sealed)
    }

    /** A new sign-in, or a token instead of one: the same agent, connected another way (decision 43). */
    suspend fun reconnect(id: String, key: String, signIn: SignIn?) = mutex.withLock {
        val current = loaded()
        if (current.none { it.id == id }) return@withLock
        val fresh = sealed(key, id)
        write(current.map { if (it.id == id) it.copy(sealedKey = fresh, signIn = signIn) else it })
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
