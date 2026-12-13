// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.chats

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.xblackbytesx.slopbuddy.data.chat.ChatDb
import com.xblackbytesx.slopbuddy.data.chat.PhotoRow
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Decision 21: a schema bump needs a written migration. This builds a
 * version 1 database from its exported schema, with a chat in it, then
 * opens it with today's code: Room checks the migrated tables against
 * version 2 and refuses to open on any difference.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = android.app.Application::class)
class ChatDbMigrationTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun version1KeepsItsChatsAndGainsPhotos() = runBlocking {
        val file = File(tmp.root, "chats.db")
        val schema = Json.parseToJsonElement(File("schemas/${ChatDb::class.java.name}/1.json").readText()).jsonObject["database"]!!.jsonObject
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            for (entity in schema["entities"]!!.jsonArray) {
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            schema["setupQueries"]!!.jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.execSQL("INSERT INTO chats VALUES ('c1', 's1', 'm', NULL, 'Ghent', 1, 1, 2, NULL, NULL)")
            db.execSQL("INSERT INTO messages (chatId, role, content, state, createdAt) VALUES ('c1', 'user', 'Trains to Ghent?', 'DONE', 1)")
            db.version = 1
        }

        val room = Room.databaseBuilder(RuntimeEnvironment.getApplication(), ChatDb::class.java, file.path)
            .addMigrations(ChatDb.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        val dao = room.dao()
        val message = dao.messagesNow("c1").single()
        assertEquals("Trains to Ghent?", message.content)
        dao.insert(PhotoRow(messageId = message.id, position = 0, file = "c1/a.jpg", mime = "image/jpeg", width = 4, height = 3))
        assertEquals(listOf("c1/a.jpg"), dao.photosNow("c1").map { it.file })
        room.close()
    }
}
