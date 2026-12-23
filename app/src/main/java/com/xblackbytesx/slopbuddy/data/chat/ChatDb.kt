// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.data.chat

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import kotlinx.coroutines.flow.Flow

/**
 * A conversation in the Chats space (decision 21). [model] is the id sent
 * to the server; [modelTitle] is how it was shown when picked (a Converge
 * persona's title), kept so the chat reads right offline. [titleFinal]:
 * named by the model or by you, so auto-titling leaves it alone.
 */
@Entity(tableName = "chats", indices = [Index("updatedAt")])
data class ChatRow(
    @PrimaryKey val id: String,
    val serverId: String,
    val model: String,
    val modelTitle: String?,
    val title: String,
    val titleFinal: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    /** Tokens the last answer counted, prompt and answer together; null until a server reports usage. */
    val usedTokens: Int?,
    /** The model's context window when last known (decision 25). */
    val contextLength: Int?,
)

@Entity(
    tableName = "messages",
    foreignKeys = [ForeignKey(entity = ChatRow::class, parentColumns = ["id"], childColumns = ["chatId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("chatId")],
)
data class MessageRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val chatId: String,
    /** "user" or "assistant". */
    val role: String,
    val content: String,
    val thinking: String? = null,
    /** The model that wrote an answer. */
    val model: String? = null,
    /** DONE, STOPPED (you stopped it, kept as far as it got) or FAILED. */
    val state: String = DONE,
    val error: String? = null,
    val createdAt: Long,
) {
    companion object {
        const val DONE = "DONE"
        const val STOPPED = "STOPPED"
        const val FAILED = "FAILED"
    }
}

/**
 * A photo sent with one of your messages (decision 38). [file] is relative
 * to the chat photo folder in no-backup storage (`<chat id>/<name>`), so a
 * restored backup (decision 39) finds it wherever that folder is.
 */
@Entity(
    tableName = "message_photos",
    foreignKeys = [ForeignKey(entity = MessageRow::class, parentColumns = ["id"], childColumns = ["messageId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("messageId")],
)
data class PhotoRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val messageId: Long,
    val position: Int,
    val file: String,
    val mime: String,
    val width: Int,
    val height: Int,
)

/** One search result: the chat, and the first message that matched (if the title didn't). */
data class SearchHit(
    val id: String,
    val serverId: String,
    val model: String,
    val modelTitle: String?,
    val title: String,
    val updatedAt: Long,
    val snippet: String?,
)

@Dao
interface ChatDao {
    @Query("SELECT * FROM chats ORDER BY updatedAt DESC")
    fun chats(): Flow<List<ChatRow>>

    @Query("SELECT * FROM chats WHERE id = :id")
    fun chat(id: String): Flow<ChatRow?>

    @Query("SELECT * FROM chats ORDER BY updatedAt DESC")
    suspend fun chatsNow(): List<ChatRow>

    @Query("SELECT * FROM chats WHERE id = :id")
    suspend fun chatNow(id: String): ChatRow?

    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY id")
    fun messages(chatId: String): Flow<List<MessageRow>>

    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY id")
    suspend fun messagesNow(chatId: String): List<MessageRow>

    @Query("SELECT p.* FROM message_photos p JOIN messages m ON m.id = p.messageId WHERE m.chatId = :chatId ORDER BY p.messageId, p.position")
    fun photos(chatId: String): Flow<List<PhotoRow>>

    @Query("SELECT p.* FROM message_photos p JOIN messages m ON m.id = p.messageId WHERE m.chatId = :chatId ORDER BY p.messageId, p.position")
    suspend fun photosNow(chatId: String): List<PhotoRow>

    @Query("SELECT file FROM message_photos")
    suspend fun photoFiles(): List<String>

    @Insert
    suspend fun insert(photo: PhotoRow): Long

    @Query("DELETE FROM message_photos WHERE messageId IN (SELECT id FROM messages WHERE chatId = :chatId)")
    suspend fun deletePhotos(chatId: String)

    /** Rows whose message is gone, where SQLite foreign keys are off. */
    @Query("DELETE FROM message_photos WHERE messageId NOT IN (SELECT id FROM messages)")
    suspend fun deleteOrphanPhotos()

    @Insert
    suspend fun insert(chat: ChatRow)

    @Insert
    suspend fun insert(message: MessageRow): Long

    @Query("UPDATE chats SET title = :title, titleFinal = 1 WHERE id = :id")
    suspend fun setTitle(id: String, title: String)

    @Query("UPDATE chats SET title = :title, titleFinal = 1 WHERE id = :id AND titleFinal = 0")
    suspend fun nameIfUnnamed(id: String, title: String)

    /** A new model starts a new count: the old usage says nothing about its window. */
    @Query("UPDATE chats SET serverId = :serverId, model = :model, modelTitle = :modelTitle, contextLength = :contextLength, usedTokens = NULL WHERE id = :id")
    suspend fun setModel(id: String, serverId: String, model: String, modelTitle: String?, contextLength: Int?)

    @Query("UPDATE chats SET updatedAt = :at WHERE id = :id")
    suspend fun touch(id: String, at: Long)

    @Query("UPDATE chats SET usedTokens = :used, contextLength = COALESCE(:contextLength, contextLength) WHERE id = :id")
    suspend fun setUsage(id: String, used: Int, contextLength: Int?)

    @Query("UPDATE messages SET content = :content WHERE id = :id")
    suspend fun setContent(id: Long, content: String)

    @Query("DELETE FROM messages WHERE chatId = :chatId AND id > :afterId")
    suspend fun deleteAfter(chatId: String, afterId: Long)

    @Query("DELETE FROM chats WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM messages WHERE chatId = :chatId")
    suspend fun deleteMessages(chatId: String)

    /**
     * Chats whose title or any message contains [pattern] (a LIKE pattern
     * with `\` as escape), newest first, with the first matching message.
     */
    @Query(
        """
        SELECT c.id, c.serverId, c.model, c.modelTitle, c.title, c.updatedAt,
            (SELECT m.content FROM messages m WHERE m.chatId = c.id AND m.content LIKE :pattern ESCAPE '\' ORDER BY m.id LIMIT 1) AS snippet
        FROM chats c
        WHERE c.title LIKE :pattern ESCAPE '\'
            OR EXISTS (SELECT 1 FROM messages m WHERE m.chatId = c.id AND m.content LIKE :pattern ESCAPE '\')
        ORDER BY c.updatedAt DESC
        LIMIT 100
        """,
    )
    suspend fun search(pattern: String): List<SearchHit>
}

@Database(entities = [ChatRow::class, MessageRow::class, PhotoRow::class], version = 2, exportSchema = true)
abstract class ChatDb : RoomDatabase() {
    abstract fun dao(): ChatDao

    companion object {
        /** In no-backup storage, like everything else (decision 8). */
        fun open(context: Context): ChatDb =
            Room.databaseBuilder(context, ChatDb::class.java, File(context.noBackupFilesDir, "chats.db").path)
                .addMigrations(MIGRATION_1_2)
                .build()

        /** Photos with your messages (decision 38). Written by hand, as decision 21 asks. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `message_photos` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`messageId` INTEGER NOT NULL, `position` INTEGER NOT NULL, `file` TEXT NOT NULL, `mime` TEXT NOT NULL, " +
                        "`width` INTEGER NOT NULL, `height` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`messageId`) REFERENCES `messages`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_message_photos_messageId` ON `message_photos` (`messageId`)")
            }
        }
    }
}
