// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.chats

import android.database.sqlite.SQLiteException
import com.xblackbytesx.slopbuddy.data.ChatServer
import com.xblackbytesx.slopbuddy.data.ServerStore
import com.xblackbytesx.slopbuddy.data.chat.ChatStore
import com.xblackbytesx.slopbuddy.data.chat.MessageRow
import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.openai.ChatEvent
import com.xblackbytesx.slopbuddy.protocol.openai.ChatMessage
import com.xblackbytesx.slopbuddy.protocol.openai.ModelEntry
import com.xblackbytesx.slopbuddy.protocol.openai.OpenAiClient
import com.xblackbytesx.slopbuddy.protocol.openai.OpenAiEndpoint
import com.xblackbytesx.slopbuddy.protocol.openai.ThinkTags
import com.xblackbytesx.slopbuddy.protocol.openai.Usage
import com.xblackbytesx.slopbuddy.security.SecretUnavailable
import com.xblackbytesx.slopbuddy.share.Photo
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/** Where an answer being written is. */
enum class ReplyPhase { WRITING, DONE, STOPPED, FAILED }

/**
 * An answer as it is written. Once it ends it is saved ([savedId]); the
 * screen shows the saved copy as soon as it has it, so nothing jumps.
 * [note]: something to say under it ("cut off at the length limit").
 */
data class Reply(
    val chatId: String,
    val text: String = "",
    val thinking: String? = null,
    val phase: ReplyPhase = ReplyPhase.WRITING,
    val error: String? = null,
    val note: String? = null,
    val savedId: Long? = null,
) {
    val isWriting: Boolean get() = phase == ReplyPhase.WRITING
}

/** What a chat talks to: a model or persona on a server. */
data class ModelChoice(val serverId: String, val model: String, val title: String?, val contextLength: Int?)

/**
 * Owns every answer being written, for the whole process (decision 22),
 * so leaving a chat never cuts an answer off. Unlike Hermes runs, an
 * OpenAI stream cannot be resumed: if Android ends the app mid-answer, your
 * message is saved and the answer can be asked for again.
 */
class ChatHub(
    private val store: ChatStore,
    private val servers: ServerStore,
    private val http: OkHttpClient,
    private val openKey: (sealed: ByteArray, aad: String) -> String,
    private val scope: CoroutineScope,
) {
    private val replies = MutableStateFlow<Map<String, Reply>>(emptyMap())
    private val jobs = ConcurrentHashMap<String, Job>()
    /** One exchange starts, changes or goes at a time: a double tap never saves a message twice. */
    private val turn = Mutex()

    /** A client and the server it was made for: one made for an older key or address is never used again. */
    private class Connected(val server: ChatServer, val client: OpenAiClient)

    private val clients = ConcurrentHashMap<String, Connected>()
    private val catalog = MutableStateFlow<Map<String, List<ModelEntry>>>(emptyMap())

    /** Every reply this process knows, for the notifications (decision 28). */
    val allReplies: Flow<Map<String, Reply>> = replies

    fun reply(chatId: String): Flow<Reply?> = replies.map { it[chatId] }.distinctUntilChanged()

    /** Chats with an answer being written, for the rings in the chat list. */
    val writing: Flow<Set<String>> = replies.map { all -> all.filterValues { it.isWriting }.keys }.distinctUntilChanged()

    /** Models per server, as last fetched. */
    val models: Flow<Map<String, List<ModelEntry>>> = catalog

    suspend fun loadModels(serverId: String, refresh: Boolean = false): List<ModelEntry> {
        if (!refresh) catalog.value[serverId]?.let { return it }
        val list = client(serverId).models()
        catalog.update { it + (serverId to list) }
        return list
    }

    fun knownModel(serverId: String, model: String): ModelEntry? = catalog.value[serverId]?.firstOrNull { it.id == model }

    /** Starts a chat with its first message and returns its id. */
    suspend fun start(choice: ModelChoice, text: String, photos: List<Photo> = emptyList()): String = owned {
        store.create(choice.serverId, choice.model, choice.title, choice.contextLength, text, photos).also(::generate)
    }

    /**
     * The hub does these, not the caller: leaving the screen right after
     * pressing Send never saves half of it or leaves your message unanswered
     * (decision 22).
     */
    private suspend fun <T> owned(block: suspend () -> T): T = scope.async { turn.withLock { block() } }.await()

    /** False when an answer is still being written: nothing was saved, so the photos stay with you. */
    suspend fun send(chatId: String, text: String, photos: List<Photo> = emptyList()): Boolean = owned {
        if (replies.value[chatId]?.isWriting == true) return@owned false
        store.addYours(chatId, text, photos)
        generate(chatId)
        true
    }

    /** Answers your last message again (decision 27). */
    suspend fun regenerate(chatId: String): Unit = owned {
        stopAndWait(chatId)
        if (store.dropLastAnswer(chatId)) generate(chatId)
    }

    /** Replaces your last message and answers it again (decision 27). */
    suspend fun editLast(chatId: String, text: String): Unit = owned {
        stopAndWait(chatId)
        if (store.editLast(chatId, text)) generate(chatId)
    }

    /** Stops the answer; what came so far is kept. */
    fun stop(chatId: String) {
        jobs[chatId]?.cancel()
    }

    suspend fun switchModel(chatId: String, choice: ModelChoice) {
        store.setModel(chatId, choice.serverId, choice.model, choice.title, choice.contextLength)
    }

    suspend fun delete(chatId: String): Unit = owned {
        stopAndWait(chatId)
        replies.update { it - chatId }
        store.delete(chatId)
    }

    /** After a server is removed: its key leaves memory. An answer already being written still finishes. */
    fun forgetServer(serverId: String) {
        clients.remove(serverId)
        catalog.update { it - serverId }
    }

    private suspend fun stopAndWait(chatId: String) {
        jobs[chatId]?.let { it.cancel(); it.join() }
    }

    /** Checks the server still exists on every call, so a removed server's key never comes back into memory. */
    private suspend fun client(serverId: String): OpenAiClient {
        val server = servers.find(serverId) ?: run {
            clients.remove(serverId)
            throw ServerGone()
        }
        clients[serverId]?.let { if (it.server == server) return it.client }
        val key = server.sealedKey?.let { sealed ->
            withContext(Dispatchers.IO) { openKey(Base64.getDecoder().decode(sealed), server.id) }
        }
        val client = OpenAiClient(OpenAiEndpoint(server.baseUrl.toHttpUrl(), key), http)
        clients[serverId] = Connected(server, client)
        return client
    }

    private fun generate(chatId: String) {
        jobs.remove(chatId)?.cancel()
        replies.update { it + (chatId to Reply(chatId)) }
        // Undispatched, so a Stop pressed at once finds the job and the answer always gets its end.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val self = coroutineContext.job
            jobs[chatId] = self
            val text = StringBuilder()
            val thinking = StringBuilder()
            var usage: Usage? = null
            var finish: String? = null
            var published = 0L
            fun publish(force: Boolean) {
                // At most ~25 updates a second: smooth, without re-laying out every token.
                val now = System.nanoTime()
                if (!force && now - published < 40_000_000L) return
                published = now
                val split = ThinkTags.split(text.toString())
                replies.update {
                    it + (chatId to Reply(chatId, split.answer, joinThinking(thinking, split.thinking)))
                }
            }

            suspend fun end(phase: ReplyPhase, error: String?) {
                val chat = store.chatNow(chatId) ?: return
                val split = ThinkTags.split(text.toString())
                val answer = split.answer.trim()
                val thought = joinThinking(thinking, split.thinking)
                val note = if (phase == ReplyPhase.DONE && finish == "length") "Cut off at the model's length limit." else null
                val state = when (phase) {
                    ReplyPhase.FAILED -> MessageRow.FAILED
                    ReplyPhase.STOPPED -> MessageRow.STOPPED
                    else -> MessageRow.DONE
                }
                val worthSaving = answer.isNotEmpty() || (phase == ReplyPhase.DONE && thought != null)
                val used = usage?.let { u -> u.totalTokens ?: ((u.promptTokens ?: 0) + (u.completionTokens ?: 0)).takeIf { it > 0 } }
                val window = knownModel(chat.serverId, chat.model)?.contextLength ?: chat.contextLength
                val savedId = if (worthSaving) {
                    store.saveAnswer(chatId, answer, thought, chat.model, state, error ?: note, used, window)
                } else {
                    null
                }
                replies.update {
                    it + (chatId to Reply(chatId, answer, thought, phase, error, note, savedId))
                }
                if (phase == ReplyPhase.DONE && savedId != null && !chat.titleFinal) nameChat(chatId)
            }

            try {
                val chat = store.chatNow(chatId) ?: return@launch
                client(chat.serverId).chat(chat.model, store.history(chatId)).collect { event ->
                    when (event) {
                        is ChatEvent.Text -> text.append(event.text)
                        is ChatEvent.Thinking -> thinking.append(event.text)
                        is ChatEvent.Tokens -> usage = event.usage
                        is ChatEvent.Finished -> finish = event.reason
                    }
                    publish(force = false)
                }
                end(ReplyPhase.DONE, null)
            } catch (e: CancellationException) {
                withContext(NonCancellable) { end(ReplyPhase.STOPPED, null) }
                throw e
            } catch (e: Exception) {
                try {
                    end(ReplyPhase.FAILED, describeChat(e))
                } catch (unsaved: SQLiteException) {
                    // The disk is full: the answer stays on screen, unsaved, and says so.
                    replies.update {
                        val sofar = it[chatId] ?: Reply(chatId)
                        it + (chatId to sofar.copy(phase = ReplyPhase.FAILED, error = "This phone couldn't save the answer."))
                    }
                }
            } finally {
                jobs.remove(chatId, self)
            }
        }
    }

    /**
     * After the first answer, the same model gets one tiny request to name
     * the chat (decision 26). If that fails, the first message stays the
     * title. Your own rename always wins (titleFinal).
     */
    private fun nameChat(chatId: String) {
        scope.launch {
            val chat = store.chatNow(chatId) ?: return@launch
            val history = store.history(chatId, withPhotos = false)
            if (chat.titleFinal || history.count { it.role == ChatMessage.USER } != 1) return@launch
            val transcript = history.joinToString("\n\n") { m ->
                (if (m.role == ChatMessage.USER) "User: " else "Assistant: ") + m.content.take(1500)
            }
            val ask = ChatMessage(
                ChatMessage.USER,
                "Give this conversation a short title of at most six words, in the language it is written in. " +
                    "Reply with the title only, no quotes.\n\n$transcript",
            )
            val title = runCatching { cleanTitle(client(chat.serverId).complete(chat.model, listOf(ask), maxTokens = 200)) }.getOrNull()
            if (title != null) store.nameIfUnnamed(chatId, title)
        }
    }

    private class ServerGone : IllegalStateException("server removed")

    companion object {
        private fun joinThinking(streamed: CharSequence, inline: String?): String? =
            listOf(streamed.toString().trim(), inline?.trim().orEmpty()).filter { it.isNotEmpty() }.joinToString("\n\n").ifEmpty { null }

        /** A model's title answer, tidied: no reasoning, quotes, markdown or end period; at most 60 characters. */
        fun cleanTitle(raw: String): String? {
            val line = ThinkTags.split(raw).answer.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
            var t = line.removePrefix("Title:").removePrefix("title:").trim()
            t = t.trim('"', '\'', '*', '#', '`', '“', '”', '‘', '’', ' ').trimEnd('.')
            if (t.isEmpty()) return null
            return if (t.length <= 60) t else t.take(59).trimEnd() + "…"
        }

        fun describeChat(e: Throwable): String = when (e) {
            is WireError.Unauthorized -> "The server refused the key."
            is WireError.Unreachable -> "Can't reach the server."
            is WireError.CleartextRefused -> "Refused to talk over plain http to a public address."
            is WireError.Redirected -> "The server tried to redirect; SlopBuddy doesn't follow redirects with a key."
            is WireError.NotFound -> "The server doesn't know this model (anymore)."
            is WireError.Server -> e.message ?: "The server ran into a problem."
            is WireError.Protocol -> "The answer didn't look like an OpenAI-compatible server's."
            is SecretUnavailable -> "This phone can't open the saved key. Unlock the phone, or add the server again."
            is ServerGone -> "This chat's server was removed."
            else -> "Something went wrong."
        }
    }
}
