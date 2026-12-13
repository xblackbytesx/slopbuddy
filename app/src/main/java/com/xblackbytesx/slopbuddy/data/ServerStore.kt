// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.data

import android.util.AtomicFile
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
import kotlinx.serialization.json.Json

/**
 * What kind of server a chat server is, as the person declared it
 * (decision 20). Never guessed from the address or the answers.
 */
@Serializable
enum class ServerKind {
    /** Converge: personas are offered first, with their titles and descriptions. */
    CONVERGE,
    /** Any other OpenAI-compatible server: a plain list of models. */
    OPENAI,
}

/**
 * One server for the Chats space. [baseUrl] is the API base as entered
 * (`.../v1`). [sealedKey] null: the server takes no key.
 */
@Serializable
data class ChatServer(
    val id: String,
    val name: String,
    val kind: ServerKind,
    val baseUrl: String,
    val sealedKey: String? = null,
    val createdAt: Long,
) {
    override fun toString(): String = "ChatServer($id, $name, $kind, $baseUrl)" // never the sealed key
}

/**
 * The chat servers, in one small JSON file in `noBackupFilesDir`, written
 * atomically, like the agents (decision 8).
 */
class ServerStore(private val dir: File, private val seal: (plain: String, aad: String) -> ByteArray) {
    private val file = AtomicFile(File(dir, "chat-servers.json"))
    private val mutex = Mutex()
    private val _servers = MutableStateFlow<List<ChatServer>?>(null)

    /** null until loaded. */
    val servers: StateFlow<List<ChatServer>?> = _servers.asStateFlow()

    suspend fun load() = mutex.withLock {
        if (_servers.value != null) return@withLock
        _servers.value = withContext(Dispatchers.IO) {
            runCatching { json.decodeFromString(serializer, file.readFully().decodeToString()) }.getOrDefault(emptyList())
        }
    }

    fun find(id: String): ChatServer? = _servers.value?.firstOrNull { it.id == id }

    suspend fun add(name: String, kind: ServerKind, baseUrl: String, apiKey: String?): ChatServer = mutex.withLock {
        val id = UUID.randomUUID().toString()
        val server = ChatServer(
            id = id,
            name = name,
            kind = kind,
            baseUrl = baseUrl,
            sealedKey = apiKey?.let { Base64.getEncoder().encodeToString(seal(it, id)) },
            createdAt = System.currentTimeMillis(),
        )
        write(_servers.value.orEmpty() + server)
        server
    }

    /** As [AgentStore.restore]: keys sealed again on this phone; same id replaces. */
    suspend fun restore(items: List<Pair<ChatServer, String?>>) = mutex.withLock {
        val sealed = items.map { (s, key) -> s.copy(sealedKey = key?.let { Base64.getEncoder().encodeToString(seal(it, s.id)) }) }
        val ids = sealed.map { it.id }.toSet()
        write(_servers.value.orEmpty().filterNot { it.id in ids } + sealed)
    }

    suspend fun remove(id: String) = mutex.withLock {
        write(_servers.value.orEmpty().filterNot { it.id == id })
    }

    private suspend fun write(list: List<ChatServer>) {
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            val out = file.startWrite()
            try {
                out.write(json.encodeToString(serializer, list).encodeToByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }
        _servers.value = list
    }
}

private val json = Json { ignoreUnknownKeys = true }
private val serializer = ListSerializer(ChatServer.serializer())
