// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.chats

import androidx.room.Room
import com.xblackbytesx.slopbuddy.FakeCodec
import com.xblackbytesx.slopbuddy.FakeConverge
import com.xblackbytesx.slopbuddy.data.ServerKind
import com.xblackbytesx.slopbuddy.data.ServerStore
import com.xblackbytesx.slopbuddy.data.chat.ChatDb
import com.xblackbytesx.slopbuddy.data.chat.ChatStore
import com.xblackbytesx.slopbuddy.data.chat.MessageRow
import com.xblackbytesx.slopbuddy.protocol.openai.ChatMessage
import com.xblackbytesx.slopbuddy.share.Photo
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The chat history and the hub that writes into it, against a fake
 * Converge: what is saved after an answer, a stop and a failure; regenerate
 * and edit (decision 27); auto titles (decision 26); search (decision 21).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = android.app.Application::class)
class ChatHubTest {
    private val server = MockWebServer()
    private val converge = FakeConverge()
    private lateinit var db: ChatDb
    private lateinit var store: ChatStore
    private lateinit var servers: ServerStore
    private lateinit var hub: ChatHub
    private lateinit var dir: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var serverId: String

    @Before fun start() = runBlocking {
        server.dispatcher = converge
        server.start()
        dir = Files.createTempDirectory("chats").toFile()
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDb::class.java).build()
        store = ChatStore(db, File(dir, "chat-photos"))
        servers = ServerStore(dir) { plain, aad -> FakeCodec.seal(plain.encodeToByteArray(), aad) }
        servers.load()
        serverId = servers.add("Converge", ServerKind.CONVERGE, server.url("/v1").toString(), "converge-key").id
        hub = ChatHub(store, servers, OkHttpClient(), { sealed, aad -> FakeCodec.open(sealed, aad).decodeToString() }, scope)
    }

    @After fun stop() {
        scope.cancel()
        db.close()
        server.close()
        dir.deleteRecursively()
    }

    private fun choice(model: String = "trip-planner") = ModelChoice(serverId, model, "Trip planner", 131072)

    private suspend fun finished(chatId: String): Reply =
        withTimeout(10_000) { hub.reply(chatId).first { it != null && !it.isWriting && it.savedId != null || it?.phase == ReplyPhase.FAILED && !it.isWriting } }!!

    private suspend fun eventually(what: String, check: suspend () -> Boolean) {
        withTimeout(10_000) { while (!check()) delay(20) }
        assertTrue(what, check())
    }

    private fun streamed() = converge.requests.filter { "\"stream\":true" in it }

    @Test fun answerIsSavedWithThinkingUsageAndATitle() = runBlocking {
        val id = hub.start(choice(), "Cheapest way to Ghent for a weekend?\nWe are two.")
        assertEquals("Cheapest way to Ghent for a weekend?", store.chatNow(id)!!.title)

        val reply = finished(id)
        assertEquals(ReplyPhase.DONE, reply.phase)
        val messages = db.dao().messagesNow(id)
        assertEquals(listOf(ChatMessage.USER, ChatMessage.ASSISTANT), messages.map { it.role })
        val answer = messages.last()
        assertEquals(FakeConverge.ANSWER_TEXT, answer.content)
        assertTrue(answer.thinking!!.startsWith("They want a weekend"))
        assertEquals(MessageRow.DONE, answer.state)
        assertEquals(reply.savedId, answer.id)

        val chat = store.chatNow(id)!!
        assertEquals(52000, chat.usedTokens)
        assertEquals(131072, chat.contextLength)
        assertTrue("include_usage asked for", "\"include_usage\":true" in streamed().single())

        eventually("named by the model") { store.chatNow(id)!!.titleFinal }
        assertEquals("Weekend trains to Ghent", store.chatNow(id)!!.title)
    }

    @Test fun yourRenameWinsOverTheAutoTitle() = runBlocking {
        val id = hub.start(choice(), "Plan Ghent")
        store.setTitle(id, "Ghent, my way")
        finished(id)
        delay(300)
        assertEquals("Ghent, my way", store.chatNow(id)!!.title)
    }

    @Test fun stopKeepsWhatCameSoFar() = runBlocking {
        val id = hub.start(choice("slow"), "Count slowly")
        withTimeout(10_000) { hub.reply(id).first { (it?.text?.length ?: 0) > 10 } }
        hub.stop(id)
        val reply = finished(id)
        assertEquals(ReplyPhase.STOPPED, reply.phase)
        val saved = db.dao().messagesNow(id).last()
        assertEquals(MessageRow.STOPPED, saved.state)
        assertTrue(saved.content.startsWith("word1 "))
        // Stopped answers are still context for the next message.
        assertEquals(2, store.history(id).size)
    }

    @Test fun stopWorksWhileTheServerSaysNothing() = runBlocking {
        val id = hub.start(choice("silent"), "Anyone there?")
        eventually("asked") { streamed().isNotEmpty() }
        hub.stop(id)
        withTimeout(5_000) { hub.reply(id).first { it == null || !it.isWriting } }
        assertEquals("your message stays", "Anyone there?", db.dao().messagesNow(id).first().content)
    }

    @Test fun leavingTheScreenRightAfterSendLosesNothing() = runBlocking {
        val id = hub.start(choice(), "First")
        finished(id)
        // Undispatched: the call has begun when its caller goes away.
        launch(start = CoroutineStart.UNDISPATCHED) { hub.send(id, "Second, then I left") }.cancel()
        eventually("sent and answered") { db.dao().messagesNow(id).let { it.size == 4 && it[2].content == "Second, then I left" } }
    }

    @Test fun aFailedAnswerIsShownButNeverSentBack() = runBlocking {
        val id = hub.start(choice("broken"), "Hello")
        val reply = finished(id)
        assertEquals(ReplyPhase.FAILED, reply.phase)
        assertEquals("Upstream model crashed", reply.error)
        assertEquals(MessageRow.FAILED, db.dao().messagesNow(id).last().state)
        assertEquals(listOf(ChatMessage.USER), store.history(id).map { it.role })
        assertFalse(store.chatNow(id)!!.titleFinal)
    }

    @Test fun regenerateReplacesOnlyTheLastAnswer() = runBlocking {
        val id = hub.start(choice(), "First question")
        finished(id)
        hub.send(id, "Second question")
        eventually("second answer saved") { db.dao().messagesNow(id).size == 4 }
        val before = db.dao().messagesNow(id)

        hub.regenerate(id)
        eventually("answered again") { db.dao().messagesNow(id).let { it.size == 4 && it.last().id != before.last().id } }
        val after = db.dao().messagesNow(id)
        assertEquals(before.take(3), after.take(3))
        assertEquals(3, streamed().size)
        // The resend holds the first answer only, then your last message.
        val resend = streamed().last()
        assertEquals(1, Regex("\"role\":\"assistant\"").findAll(resend).count())
        assertTrue(resend.indexOf("Second question") > resend.indexOf("\"role\":\"assistant\""))
    }

    @Test fun editReplacesYourLastMessageAndWhatFollowed() = runBlocking {
        val id = hub.start(choice(), "Ghent or Bruges?")
        finished(id)
        hub.editLast(id, "Ghent or Antwerp?")
        eventually("answered the edit") { db.dao().messagesNow(id).let { it.size == 2 && it.last().role == ChatMessage.ASSISTANT } }
        val messages = db.dao().messagesNow(id)
        assertEquals("Ghent or Antwerp?", messages.first().content)
        assertEquals(2, streamed().size)
    }

    @Test fun switchingModelMovesTheChatAndResetsTheMeter() = runBlocking {
        val id = hub.start(choice(), "Hi")
        finished(id)
        hub.switchModel(id, ModelChoice(serverId, "sous-chef", "Sous-chef", 32768))
        val chat = store.chatNow(id)!!
        assertEquals("sous-chef", chat.model)
        assertEquals(32768, chat.contextLength)
        assertNull(chat.usedTokens)
    }

    @Test fun aRemovedServerFailsPolitely() = runBlocking {
        val id = hub.start(choice(), "Hi")
        finished(id)
        hub.forgetServer(serverId)
        servers.remove(serverId)
        hub.send(id, "Still there?")
        val reply = finished(id)
        assertEquals("This chat's server was removed.", reply.error)
    }

    @Test fun searchFindsTitlesAndMessagesAndEscapesWildcards() = runBlocking {
        val a = store.create(serverId, "m", null, null, "Hotdog stand in Ghent")
        val b = store.create(serverId, "m", null, null, "Recipes")
        store.saveAnswer(b, "Use 50% butter and the rest_oil", null, "m", MessageRow.DONE, null, null, null)
        store.create(serverId, "m", null, null, "Something 5000 else")

        assertEquals(listOf(a), store.search("ghent").map { it.id })
        val hit = store.search("50%").single()
        assertEquals(b, hit.id)
        assertEquals("Use 50% butter and the rest_oil", hit.snippet)
        assertEquals(listOf(b), store.search("t_o").map { it.id })
        assertTrue(store.search("   ").isEmpty())
    }

    @Test fun deletingAChatDeletesItsMessages() = runBlocking {
        val id = store.create(serverId, "m", null, null, "Bye")
        store.saveAnswer(id, "Bye!", null, "m", MessageRow.DONE, null, 10, null)
        hub.delete(id)
        assertNull(store.chatNow(id))
        assertTrue(db.dao().messagesNow(id).isEmpty())
        assertNotNull(servers.find(serverId))
    }

    private fun photo(name: String): Photo {
        val f = File(dir, "cache/$name.jpg").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)) }
        return Photo(f.path, "image/jpeg", 640, 480)
    }

    /** Decision 38: a photo goes with its message and your next two, then a note takes its place. */
    @Test fun photosGoWithTheirMessageAndTheNextTwoThenANote() = runBlocking {
        val id = hub.start(choice(), "Which plant is this?", listOf(photo("leaf")))
        finished(id)
        val kept = db.dao().photosNow(id).single()
        assertTrue("moved out of the cache into the chat's folder", store.fileOf(kept).isFile && !File(dir, "cache/leaf.jpg").exists())
        assertEquals("$id/leaf.jpg", kept.file)
        // The title is asked for after the first answer, while the chat has one message of yours (decision 26).
        eventually("named") { store.chatNow(id)!!.titleFinal }
        for (q in listOf("How often to water it?", "And light?", "Thanks! Anything else?")) {
            // send() marks the new answer as being written before it returns, so this waits for the new one.
            assertTrue(hub.send(id, q))
            finished(id)
        }
        val bodies = streamed()
        assertEquals(4, bodies.size)
        bodies.take(3).forEachIndexed { i, b -> assertTrue("request ${i + 1} carries the photo", "data:image/jpeg;base64," in b && "\"image_url\"" in b) }
        assertFalse("the fourth no longer does", "data:image" in bodies[3])
        assertTrue(bodies[3], "no longer attached" in bodies[3] && "Which plant is this?" in bodies[3])

        val title = converge.requests.first { "\"stream\":false" in it }
        assertFalse("titles never get photos", "data:image" in title)
        assertTrue(title, "[photo]" in title)
    }

    @Test fun aPhotoAloneStartsAChatTitledPhoto() = runBlocking {
        val id = hub.start(choice(), "  ", listOf(photo("a")))
        assertEquals("Photo", store.chatNow(id)!!.title)
        finished(id)
        val body = streamed().single()
        assertTrue(body, "\"image_url\"" in body && "\"type\":\"text\"" !in body)
    }

    @Test fun photoFilesGoWithTheirChatAndStraysAreSwept() = runBlocking {
        val id = hub.start(choice(), "Look", listOf(photo("b"), photo("c")))
        finished(id)
        val chatDir = File(dir, "chat-photos/$id")
        assertEquals(2, chatDir.list()!!.size)
        val stray = File(chatDir, "stray.jpg").apply { writeBytes(byteArrayOf(1)) }
        store.sweep()
        assertFalse("a file no message knows is swept", stray.exists())
        assertEquals(2, chatDir.list()!!.size)
        hub.delete(id)
        assertFalse(chatDir.exists())
        assertTrue(db.dao().photoFiles().isEmpty())
    }
}
