// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.agents

import android.app.NotificationManager
import androidx.room.Room
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.FakeCodec
import com.xblackbytesx.slopbuddy.FakeOdysseus
import com.xblackbytesx.slopbuddy.data.Agent
import com.xblackbytesx.slopbuddy.data.AgentKind
import com.xblackbytesx.slopbuddy.data.AgentStore
import com.xblackbytesx.slopbuddy.data.SignIn
import com.xblackbytesx.slopbuddy.data.chat.ChatDb
import com.xblackbytesx.slopbuddy.notify.Notifier
import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice
import com.xblackbytesx.slopbuddy.ui.agents.ConnectOutcome
import com.xblackbytesx.slopbuddy.ui.agents.checkOdysseusToken
import com.xblackbytesx.slopbuddy.ui.agents.signInToOdysseus
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Odysseus agents through the real hub, store and HTTP stack, against [FakeOdysseus] (decision 43). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = android.app.Application::class)
class OdysseusHubTest {
    private val server = MockWebServer()
    private val odysseus = FakeOdysseus()
    private val context = RuntimeEnvironment.getApplication()
    private val graphs = mutableListOf<AppGraph>()

    @Before fun start() {
        context.noBackupFilesDir.listFiles()?.forEach { it.delete() }
        server.dispatcher = odysseus
        server.start()
    }

    @After fun stop() {
        graphs.forEach { it.scope.cancel() }
        server.close()
    }

    private fun graph() = AppGraph(context, FakeCodec) { Room.inMemoryDatabaseBuilder(it, ChatDb::class.java).build() }.also { graphs += it }

    private suspend fun AppGraph.signedIn(): Agent {
        agents.load()
        val ok = signInToOdysseus(this, server.url("/"), "anna", FakeOdysseus.PASSWORD, null) as ConnectOutcome.Ok
        return agents.add("Penelope", server.url("/").toString().trimEnd('/'), null, ok.key, AgentKind.ODYSSEUS, ok.signIn)
    }

    private suspend fun AppGraph.limited(): Agent {
        agents.load()
        return agents.add("Penelope", server.url("/").toString().trimEnd('/'), null, FakeOdysseus.TOKEN, AgentKind.ODYSSEUS)
    }

    private suspend fun AppGraph.turn(agent: Agent, sid: String = "s1", until: (LiveTurn) -> Boolean): LiveTurn =
        withTimeout(10_000) { hub.live(agent.id, sid).first { it != null && until(it) }!! }

    private fun LiveTurn.steps() = parts.filterIsInstance<TurnPart.Steps>().flatMap { it.steps }
    private fun LiveTurn.prose() = parts.filterIsInstance<TurnPart.Prose>().map { it.text }

    @Test fun `a yes goes on in a new run, and it stays one turn`() = runBlocking {
        val graph = graph()
        val agent = graph.signedIn()
        val finished = CopyOnWriteArrayList<RunFinished>()
        val listening = launch { graph.hub.runFinished.collect { finished += it } }
        val sid = graph.hub.send(agent.id, null, "Mail Anna about Friday")
        val waiting = graph.turn(agent) { it.phase == Phase.NEEDS_YOU }
        assertEquals(listOf(ApprovalChoice.TASK, ApprovalChoice.SESSION, ApprovalChoice.DENY), waiting.approval!!.choices)
        assertEquals(Step.State.RUNNING, waiting.steps().single().state)
        assertTrue(finished.isEmpty())

        assertTrue(graph.hub.approve(agent.id, sid, waiting.approval, ApprovalChoice.TASK))
        val done = graph.turn(agent) { !it.isActive }
        assertEquals(Phase.DONE, done.phase)
        assertEquals("Mail Anna about Friday", done.yourText)
        // What it said before the question stays, and the step that waited is the one that ran.
        assertEquals(listOf("I'll write to Anna.", "Anna has your mail."), done.prose())
        assertEquals("Sent to anna" to Step.State.DONE, done.steps().single().let { it.result to it.state })
        assertEquals(done.parts.size, done.parts.map { it.key }.distinct().size)
        assertEquals("approve_task", odysseus.posts.last()["tool_approval_decision"])
        assertEquals(2, odysseus.posts.size)
        withTimeout(5_000) { while (finished.isEmpty()) delay(10) }
        assertEquals(1, finished.size)
        // Nothing left to pick up after a restart.
        withTimeout(5_000) { while (File(context.noBackupFilesDir, "active-runs.json").readText() != "[]") delay(10) }
        listening.cancel()
    }

    @Test fun `a no ends the turn, and so does stop`() = runBlocking {
        val graph = graph()
        val agent = graph.signedIn()
        graph.hub.send(agent.id, null, "Mail Anna")
        val waiting = graph.turn(agent) { it.phase == Phase.NEEDS_YOU }
        graph.hub.approve(agent.id, "s1", waiting.approval!!, ApprovalChoice.DENY)
        assertEquals(Phase.DONE, graph.turn(agent) { !it.isActive }.phase)
        assertEquals("deny", odysseus.posts.last()["tool_approval_decision"])

        graph.hub.send(agent.id, "s1", "Mail Anna after all")
        graph.turn(agent) { it.phase == Phase.NEEDS_YOU }
        graph.hub.stop(agent.id, "s1")
        assertEquals(Phase.STOPPED, graph.turn(agent) { !it.isActive }.phase)
        assertEquals("deny", odysseus.posts.last()["tool_approval_decision"])
    }

    @Test fun `a question survives the app being ended, and can still be answered`() = runBlocking {
        val before = graph()
        val agent = before.signedIn()
        before.hub.send(agent.id, null, "Mail Anna")
        before.turn(agent) { it.phase == Phase.NEEDS_YOU }
        before.scope.cancel()

        val after = graph()
        after.hub.restore()
        val waiting = after.turn(agent) { it.phase == Phase.NEEDS_YOU }
        assertTrue(after.hub.approveRequest(agent.id, "s1", "ap_1", ApprovalChoice.SESSION))
        assertEquals("approve", odysseus.posts.last()["tool_approval_decision"])
        assertEquals("ap_1", waiting.approval!!.requestId)
        assertEquals(Phase.DONE, after.turn(agent) { !it.isActive }.phase)
    }

    @Test fun `a question from the web app is found here, and its answer there is noticed`() = runBlocking {
        val graph = graph()
        val agent = graph.signedIn()
        graph.hub.adopt(agent.id, "s1")
        assertNull(graph.hub.live(agent.id, "s1").first())
        odysseus.askInWebApp("Mail Anna from the web")
        graph.hub.adopt(agent.id, "s1")
        val waiting = graph.turn(agent) { it.phase == Phase.NEEDS_YOU }
        assertEquals("Mail Anna from the web", waiting.yourText)
        assertEquals("send_email", waiting.steps().single().tool)
        odysseus.answerInWebApp("approve_task")
        assertEquals(Phase.DONE, graph.turn(agent) { !it.isActive }.phase)
        assertTrue(odysseus.posts.isEmpty())
        // Too late to answer it here.
        assertFalse(graph.hub.approveRequest(agent.id, "s1", "ap_1", ApprovalChoice.TASK))
    }

    @Test fun `a token is shown the question without answers`() = runBlocking {
        val graph = graph()
        val agent = graph.limited()
        assertTrue(agent.abilities.limited)
        odysseus.askInWebApp("Mail Anna")
        graph.hub.adopt(agent.id, "s1")
        val waiting = graph.turn(agent) { it.phase == Phase.NEEDS_YOU }
        assertEquals("Odysseus" to emptyList<ApprovalChoice>(), waiting.approval.let { it!!.answerIn to it.choices })
        assertFalse(graph.hub.approveRequest(agent.id, "s1", "ap_1", ApprovalChoice.TASK))
        assertTrue(odysseus.posts.isEmpty())
    }

    @Test fun `only a yes to one exact action can be given from a notification`() = runBlocking {
        val graph = graph()
        val agent = graph.signedIn()
        val manager = context.getSystemService(NotificationManager::class.java)
        suspend fun buttons(): List<String> {
            graph.hub.send(agent.id, "s1", "Mail Anna")
            val turn = graph.turn(agent) { it.phase == Phase.NEEDS_YOU }
            Notifier(context).apply { createChannels() }.needsYou(LiveRun(agent.id, "s1", turn), agent.name)
            graph.hub.stop(agent.id, "s1")
            graph.turn(agent) { !it.isActive }
            return shadowOf(manager).allNotifications.last().actions.orEmpty().map { it.title.toString() }
        }
        assertTrue(buttons().isEmpty())
        odysseus.exact = true
        assertEquals(listOf("Allow once", "Don't allow"), buttons())
    }

    @Test fun `stop names the run, and nothing is sent while it works`() = runBlocking {
        val graph = graph()
        val agent = graph.signedIn()
        odysseus.endless = true
        graph.hub.send(agent.id, null, "Look around")
        graph.turn(agent) { it.prose() == listOf("Looking") }
        assertFalse(agent.abilities.steer)
        assertTrue(runCatching { graph.hub.send(agent.id, "s1", "And this") }.isFailure)
        graph.hub.stop(agent.id, "s1")
        assertEquals(Phase.STOPPED, graph.turn(agent) { !it.isActive }.phase)
        assertEquals(listOf<String?>("r1"), odysseus.stops.toList())
        assertEquals(1, odysseus.posts.size)
    }

    @Test fun `a sign-in that ended says so, and signing in again brings the agent back`() = runBlocking {
        val graph = graph()
        val agent = graph.signedIn()
        assertEquals("anna", agent.signIn!!.username)
        odysseus.signIns.clear()
        assertTrue(runCatching { graph.hub.client(agent.id).sessions() }.exceptionOrNull() is WireError.SignedOut)
        val again = signInToOdysseus(graph, server.url("/"), "anna", FakeOdysseus.PASSWORD, null) as ConnectOutcome.Ok
        graph.reconnectAgent(agent.id, again.key, again.signIn)
        assertEquals(2, graph.hub.client(agent.id).sessions().sessions.size)
        assertEquals(agent.id, graph.agents.agents.value!!.single().id)

        // To a token: the sign-in it replaces is ended on the server.
        graph.reconnectAgent(agent.id, FakeOdysseus.TOKEN, null)
        withTimeout(5_000) { while ("session-2" !in odysseus.signedOut) delay(10) }
        assertTrue(graph.agents.find(agent.id)!!.abilities.limited)
    }

    @Test fun `removing a signed-in agent signs it out`() = runBlocking {
        val graph = graph()
        val agent = graph.signedIn()
        assertTrue(graph.removeAgent(agent.id))
        withTimeout(5_000) { while (odysseus.signedOut.isEmpty()) delay(10) }
        assertEquals(listOf("session-1"), odysseus.signedOut.toList())
    }

    @Test fun `a wrong password and a wrong token are refused in words`() = runBlocking {
        val graph = graph()
        val wrong = signInToOdysseus(graph, server.url("/"), "anna", "nope", "123456") as ConnectOutcome.Refused
        assertTrue(wrong.message, "password" in wrong.message)
        val token = checkOdysseusToken(graph, server.url("/"), "ody_wrong") as ConnectOutcome.Refused
        assertTrue(token.message, "refused the token" in token.message)
        assertEquals(FakeOdysseus.TOKEN, (checkOdysseusToken(graph, server.url("/"), FakeOdysseus.TOKEN) as ConnectOutcome.Ok).key)
    }

    @Test fun `an old Odysseus, an open one and something else are each refused for what they are`() = runBlocking {
        val graph = graph()
        suspend fun said(status: String): String {
            odysseus.status = status
            return (signInToOdysseus(graph, server.url("/"), "anna", FakeOdysseus.PASSWORD, null) as ConnectOutcome.Refused).message
        }
        said("""{"configured":true,"authenticated":false,"username":null,"is_admin":false,"signup_enabled":false}""").let { assertTrue(it, "too old" in it) }
        said("""{"configured":true,"auth_enabled":false}""").let { assertTrue(it, "without signing in" in it) }
        said("""{"status":"ok"}""").let { assertTrue(it, "Nothing that looks like" in it) }
        assertTrue("the password went nowhere", odysseus.signIns.isEmpty())
    }

    @Test fun `agents saved before this are Hermes, and a sign-in is saved without its secret in the clear`() = runBlocking {
        val file = File(context.noBackupFilesDir, "agents.json")
        file.writeText("""[{"id":"a1","name":"Old","baseUrl":"https://hermes.example.org","sealedKey":"a2V5","hue":0,"createdAt":1}]""")
        val store = AgentStore(context.noBackupFilesDir) { plain, aad -> FakeCodec.seal(plain.encodeToByteArray(), aad) }
        store.load()
        val old = store.find("a1")!!
        assertEquals(AgentKind.HERMES to null, old.kind to old.signIn)
        assertTrue(old.abilities.steer)
        store.add("Penelope", "https://odysseus.example.org", null, "the-session", AgentKind.ODYSSEUS, SignIn("anna", 5))
        assertFalse("the-session" in file.readText())
        val again = AgentStore(context.noBackupFilesDir) { plain, _ -> plain.encodeToByteArray() }.apply { load() }
        assertEquals(SignIn("anna", 5), again.agents.value!!.last().signIn)
        assertEquals(AgentKind.ODYSSEUS, again.agents.value!!.last().kind)
    }
}
