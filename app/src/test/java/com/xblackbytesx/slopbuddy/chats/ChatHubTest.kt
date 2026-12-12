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
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
        store = ChatStore(db)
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
}
