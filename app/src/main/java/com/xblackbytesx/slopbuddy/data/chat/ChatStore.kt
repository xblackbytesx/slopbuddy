package com.xblackbytesx.slopbuddy.data.chat

import androidx.room.withTransaction
import com.xblackbytesx.slopbuddy.protocol.openai.ChatMessage
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/**
 * The chat history on this phone (decision 21). Every change that must
 * stay consistent (a new chat with its first message, dropping the last
 * answer, editing your last message) is one transaction.
 */
class ChatStore(private val db: ChatDb, private val clock: () -> Long = System::currentTimeMillis) {
    private val dao = db.dao()

    fun chats(): Flow<List<ChatRow>> = dao.chats()
    fun chat(id: String): Flow<ChatRow?> = dao.chat(id)
    fun messages(chatId: String): Flow<List<MessageRow>> = dao.messages(chatId)
    suspend fun chatNow(id: String): ChatRow? = dao.chatNow(id)

    /** A new chat that starts with [text]; titled with it until a better title comes (decision 26). */
    suspend fun create(serverId: String, model: String, modelTitle: String?, contextLength: Int?, text: String): String {
        val id = UUID.randomUUID().toString()
        val now = clock()
        db.withTransaction {
            dao.insert(
                ChatRow(
                    id = id, serverId = serverId, model = model, modelTitle = modelTitle,
                    title = provisionalTitle(text), titleFinal = false,
                    createdAt = now, updatedAt = now, usedTokens = null, contextLength = contextLength,
                ),
            )
            dao.insert(MessageRow(chatId = id, role = ChatMessage.USER, content = text, createdAt = now))
        }
        return id
    }

    suspend fun addYours(chatId: String, text: String) {
        val now = clock()
        db.withTransaction {
            dao.insert(MessageRow(chatId = chatId, role = ChatMessage.USER, content = text, createdAt = now))
            dao.touch(chatId, now)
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
     * sent back.
     */
    suspend fun history(chatId: String): List<ChatMessage> =
        dao.messagesNow(chatId)
            .filter { it.role == ChatMessage.USER || (it.state != MessageRow.FAILED && it.content.isNotBlank()) }
            .map { ChatMessage(it.role, it.content) }

    suspend fun setTitle(chatId: String, title: String) = dao.setTitle(chatId, title)
    suspend fun setModel(chatId: String, serverId: String, model: String, modelTitle: String?, contextLength: Int?) =
        dao.setModel(chatId, serverId, model, modelTitle, contextLength)
    /** Messages first: correct even where SQLite foreign keys are off. */
    suspend fun delete(chatId: String) = db.withTransaction {
        dao.deleteMessages(chatId)
        dao.delete(chatId)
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
