// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.data.chat

import androidx.room.withTransaction
import com.xblackbytesx.slopbuddy.protocol.openai.ChatMessage
import com.xblackbytesx.slopbuddy.protocol.hermes.RunImage
import com.xblackbytesx.slopbuddy.share.Photo
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * The chat history on this phone (decision 21). Every change that must
 * stay consistent (a new chat with its first message, dropping the last
 * answer, editing your last message) is one transaction.
 */
class ChatStore(
    private val db: ChatDb,
    /** Photos sent in chats (decision 38), in no-backup storage next to the database. */
    val photoDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.dao()

    fun chats(): Flow<List<ChatRow>> = dao.chats()
    fun chat(id: String): Flow<ChatRow?> = dao.chat(id)
    fun messages(chatId: String): Flow<List<MessageRow>> = dao.messages(chatId)
    fun photos(chatId: String): Flow<List<PhotoRow>> = dao.photos(chatId)
    suspend fun chatNow(id: String): ChatRow? = dao.chatNow(id)

    fun fileOf(photo: PhotoRow): File = File(photoDir, photo.file)

    /** A new chat that starts with [text]; titled with it until a better title comes (decision 26). */
    suspend fun create(
        serverId: String,
        model: String,
        modelTitle: String?,
        contextLength: Int?,
        text: String,
        photos: List<Photo> = emptyList(),
    ): String {
        val id = UUID.randomUUID().toString()
        val now = clock()
        val kept = keep(id, photos)
        db.withTransaction {
            dao.insert(
                ChatRow(
                    id = id, serverId = serverId, model = model, modelTitle = modelTitle,
                    title = if (text.isBlank() && kept.isNotEmpty()) "Photo" else provisionalTitle(text), titleFinal = false,
                    createdAt = now, updatedAt = now, usedTokens = null, contextLength = contextLength,
                ),
            )
            val messageId = dao.insert(MessageRow(chatId = id, role = ChatMessage.USER, content = text, createdAt = now))
            kept.forEachIndexed { i, row -> dao.insert(row.copy(messageId = messageId, position = i)) }
        }
        return id
    }

    suspend fun addYours(chatId: String, text: String, photos: List<Photo> = emptyList()) {
        val now = clock()
        val kept = keep(chatId, photos)
        db.withTransaction {
            val messageId = dao.insert(MessageRow(chatId = chatId, role = ChatMessage.USER, content = text, createdAt = now))
            kept.forEachIndexed { i, row -> dao.insert(row.copy(messageId = messageId, position = i)) }
            dao.touch(chatId, now)
        }
    }

    /**
     * Moves prepared photos from the cache into the chat's folder, where
     * Android never clears them. A move that fails leaves the photo out;
     * a file moved for a message that then fails to save is swept later.
     */
    private suspend fun keep(chatId: String, photos: List<Photo>): List<PhotoRow> {
        if (photos.isEmpty()) return emptyList()
        return withContext(Dispatchers.IO) {
            val dir = File(photoDir, chatId).apply { mkdirs() }
            photos.mapNotNull { p ->
                val target = File(dir, p.file.name)
                val moved = p.file.renameTo(target) || runCatching { p.file.copyTo(target, overwrite = true); p.file.delete(); true }.getOrDefault(false)
                if (!moved) null else PhotoRow(messageId = 0, position = 0, file = "$chatId/${target.name}", mime = p.mime, width = p.width, height = p.height)
            }
        }
    }

    /** Saves an answer and returns its id. */
    suspend fun saveAnswer(
        chatId: String,
        content: String,
        thinking: String?,
        model: String,
        state: String,
        error: String?,
        usedTokens: Int?,
        contextLength: Int?,
    ): Long {
        val now = clock()
        return db.withTransaction {
            val id = dao.insert(
                MessageRow(
                    chatId = chatId, role = ChatMessage.ASSISTANT, content = content, thinking = thinking,
                    model = model, state = state, error = error, createdAt = now,
                ),
            )
            dao.touch(chatId, now)
            if (usedTokens != null) dao.setUsage(chatId, usedTokens, contextLength)
            id
        }
    }

    /**
     * Drops everything after your last message, so it can be answered again
     * (decision 27). False when there is no message of yours to answer.
     */
    suspend fun dropLastAnswer(chatId: String): Boolean = db.withTransaction {
        val lastYours = dao.messagesNow(chatId).lastOrNull { it.role == ChatMessage.USER } ?: return@withTransaction false
        dao.deleteAfter(chatId, lastYours.id)
        true
    }

    /** Replaces your last message and drops what came after it (decision 27). */
    suspend fun editLast(chatId: String, text: String): Boolean = db.withTransaction {
        val lastYours = dao.messagesNow(chatId).lastOrNull { it.role == ChatMessage.USER } ?: return@withTransaction false
        dao.setContent(lastYours.id, text)
        dao.deleteAfter(chatId, lastYours.id)
        dao.touch(chatId, clock())
        true
    }

    /**
     * What the model is sent: your messages and its finished or stopped
     * answers, oldest first. Failed answers are left out; reasoning is never
     * sent back. [withPhotos] false (chat titles): photos are named, never
     * sent.
     */
    suspend fun history(chatId: String, withPhotos: Boolean = true): List<ChatMessage> {
        val messages = dao.messagesNow(chatId)
        val photos = dao.photosNow(chatId).groupBy { it.messageId }
        val attached = if (withPhotos) PhotoWindow.attached(messages) else emptySet()
        return withContext(Dispatchers.IO) {
            messages
                .filter { it.role == ChatMessage.USER || (it.state != MessageRow.FAILED && it.content.isNotBlank()) }
                .map { m ->
                    val own = photos[m.id].orEmpty()
                    if (own.isEmpty()) return@map ChatMessage(m.role, m.content)
                    val images = if (m.id in attached) {
                        own.mapNotNull { p -> runCatching { RunImage(p.mime, fileOf(p).readBytes()) }.getOrNull() }
                    } else {
                        emptyList()
                    }
                    val missing = own.size - images.size
                    val note = if (withPhotos) PhotoWindow.note(missing) else if (missing == 1) "[photo]" else "[$missing photos]"
                    val text = if (missing > 0) listOf(m.content, note).filter { it.isNotBlank() }.joinToString("\n\n") else m.content
                    ChatMessage(m.role, text, images)
                }
        }
    }

    suspend fun setTitle(chatId: String, title: String) = dao.setTitle(chatId, title)

    /** The model's title (decision 26); one you gave meanwhile stays. */
    suspend fun nameIfUnnamed(chatId: String, title: String) = dao.nameIfUnnamed(chatId, title)

    suspend fun setModel(chatId: String, serverId: String, model: String, modelTitle: String?, contextLength: Int?) =
        dao.setModel(chatId, serverId, model, modelTitle, contextLength)

    /** Photos and messages first: correct even where SQLite foreign keys are off. Then the photo files. */
    suspend fun delete(chatId: String) {
        db.withTransaction {
            dao.deletePhotos(chatId)
            dao.deleteMessages(chatId)
            dao.delete(chatId)
        }
        withContext(Dispatchers.IO) { File(photoDir, chatId).deleteRecursively() }
    }

    /** Every chat with its messages and their photos, for a backup (decision 39). */
    suspend fun everything(): List<Triple<ChatRow, List<MessageRow>, Map<Long, List<PhotoRow>>>> =
        dao.chatsNow().map { c -> Triple(c, dao.messagesNow(c.id), dao.photosNow(c.id).groupBy { it.messageId }) }

    /**
     * Puts one chat back from a backup (decision 39), replacing a copy with
     * the same id. [photos] files already sit in [staged] (`<name>` per
     * photo); they become the chat's folder once the rows are in.
     */
    suspend fun restore(chat: ChatRow, messages: List<Pair<MessageRow, List<PhotoRow>>>, staged: File?) {
        db.withTransaction {
            dao.deletePhotos(chat.id)
            dao.deleteMessages(chat.id)
            dao.delete(chat.id)
            dao.insert(chat)
            for ((m, photos) in messages) {
                val id = dao.insert(m.copy(id = 0, chatId = chat.id))
                photos.forEachIndexed { i, p -> dao.insert(p.copy(id = 0, messageId = id, position = i, file = "${chat.id}/${File(p.file).name}")) }
            }
        }
        withContext(Dispatchers.IO) {
            val dir = File(photoDir, chat.id)
            dir.deleteRecursively()
            if (staged != null && staged.isDirectory) {
                photoDir.mkdirs()
                if (!staged.renameTo(dir)) {
                    staged.copyRecursively(dir, overwrite = true)
                    staged.deleteRecursively()
                }
            }
        }
    }

    /** Removes photo rows without a message and files without a row (an app ended mid-send, a failed save). */
    suspend fun sweep() {
        dao.deleteOrphanPhotos()
        val known = dao.photoFiles().toSet()
        withContext(Dispatchers.IO) {
            photoDir.listFiles()?.forEach { dir ->
                dir.listFiles()?.filter { "${dir.name}/${it.name}" !in known }?.forEach { it.delete() }
                if (dir.isDirectory && dir.list().isNullOrEmpty()) dir.delete()
            }
        }
    }

    suspend fun search(query: String): List<SearchHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return dao.search("%" + likeEscape(q) + "%")
    }

    companion object {
        /** The first line of your first message, cut at a word near 60 characters. */
        fun provisionalTitle(text: String): String {
            val line = text.trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (line.length <= 60) return line.ifEmpty { "New chat" }
            val cut = line.take(60)
            val space = cut.lastIndexOf(' ')
            return (if (space > 30) cut.take(space) else cut).trimEnd(',', '.', ';', ':') + "…"
        }

        /** Escapes LIKE wildcards so a search for "50%" finds "50%". */
        fun likeEscape(text: String): String = buildString {
            for (c in text) {
                if (c == '\\' || c == '%' || c == '_') append('\\')
                append(c)
            }
        }
    }
}
