// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.notify

import android.app.Notification
import android.app.NotificationManager
import androidx.room.Room
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.FakeCodec
import com.xblackbytesx.slopbuddy.FakeHermes
import com.xblackbytesx.slopbuddy.agents.LiveRun
import com.xblackbytesx.slopbuddy.agents.LiveTurn
import com.xblackbytesx.slopbuddy.agents.Phase
import com.xblackbytesx.slopbuddy.agents.TurnPart
import com.xblackbytesx.slopbuddy.data.chat.ChatDb
import com.xblackbytesx.slopbuddy.protocol.hermes.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.hermes.ApprovalRequest
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What a notification shows, where, and what its buttons may do (decisions 28, 29). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = android.app.Application::class)
class NotifierTest {
    private val context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val ask = ApprovalRequest(
        "ap_1", "rm ~/Downloads/*.dmg", "Delete 14 installer files",
        listOf(ApprovalChoice.ONCE, ApprovalChoice.SESSION, ApprovalChoice.ALWAYS, ApprovalChoice.DENY),
    )

    private fun needs(approval: ApprovalRequest) =
        LiveRun("a1", "s1", LiveTurn("run_1", "s1", "Tidy up", approval = approval, phase = Phase.NEEDS_YOU))

    private fun allText(n: Notification): String =
        listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT)
            .joinToString(" ") { n.extras.getCharSequence(it)?.toString().orEmpty() }

    @Test fun approvalOffersOnlyOnceAndDenyBehindUnlock() {
        Notifier(context).apply { createChannels() }.needsYou(needs(ask), "Sir SlopALot")
        val n = shadowOf(manager).allNotifications.single()
        assertEquals(Notifier.CH_NEEDS_YOU, n.channelId)
        assertEquals(listOf("Allow once", "Don't allow"), n.actions.map { it.title.toString() })
        assertTrue(n.actions.all { it.isAuthenticationRequired })
        assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility)
        assertEquals("An agent needs you", allText(n.publicVersion).trim())
        assertFalse("the command never shows in a notification", "rm ~/" in allText(n))
        assertTrue("Delete 14 installer files" in allText(n))
    }

    @Test fun aFinishedRunShowsTheReplyItself() {
        val turn = LiveTurn(
            "run_1", "s1", "Tidy up Downloads",
            parts = listOf(
                TurnPart.Prose("p1", "Let me look."),
                TurnPart.Prose("p2", "## Done\n\nDeleted **14** installers:\n- [Firefox](https://x.example)\n- `old.dmg`"),
            ),
            phase = Phase.DONE,
        )
        Notifier(context).apply { createChannels() }.finished(LiveRun("a1", "s1", turn), "Sir SlopALot")
        val n = shadowOf(manager).allNotifications.single()
        assertEquals("Sir SlopALot finished", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Done\n\nDeleted 14 installers:\n• Firefox\n• old.dmg", n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
        assertEquals("An agent finished", allText(n.publicVersion).trim())
    }

    @Test fun previewsAreCapped() {
        val long = "word ".repeat(400)
        assertEquals(1000, Notifier.plainPreview(long).length)
        assertEquals("a\n\nb", Notifier.plainPreview("a\n\n\n\n```kotlin\nb\n```"))
    }

    @Test fun anApprovalWithoutRequestIdOnlyOpensTheApp() {
        Notifier(context).apply { createChannels() }.needsYou(needs(ask.copy(requestId = null)), "Sir SlopALot")
        val n = shadowOf(manager).allNotifications.single()
        assertTrue(n.actions.isNullOrEmpty())
        assertTrue(n.contentIntent != null)
    }

    private fun withHermes(test: suspend (FakeHermes, newGraph: () -> AppGraph, agentId: suspend (AppGraph) -> String) -> Unit) = runBlocking {
        context.noBackupFilesDir.listFiles()?.forEach { it.delete() }
        val server = MockWebServer()
        val hermes = FakeHermes()
        server.dispatcher = hermes
        server.start()
        try {
            test(
                hermes,
                { AppGraph(context, FakeCodec) { Room.inMemoryDatabaseBuilder(it, ChatDb::class.java).build() } },
                { graph ->
                    graph.agents.load()
                    graph.agents.add("Sir SlopALot", server.url("/").toString().trimEnd('/'), null, "test-key").id
                },
            )
        } finally {
            server.close()
        }
    }

    /** The button on a notification that outlived the app's process still answers. */
    @Test fun aNotificationAnswersAfterTheAppWasEnded() = withHermes { hermes, newGraph, addAgent ->
        val before = newGraph()
        val agent = addAgent(before)
        val sid = before.hub.send(agent, null, "Tidy up Downloads")
        withTimeout(10_000) { before.hub.live(agent, sid).first { it?.phase == Phase.NEEDS_YOU } }
        before.scope.cancel()

        val after = newGraph()
        after.hub.restore()
        ApprovalReceiver.answer(after, agent, sid, "ap_1", ApprovalChoice.DENY)
        assertTrue(hermes.approvals.single(), "\"deny\"" in hermes.approvals.single())
        after.scope.cancel()
    }

    @Test fun aStopThatFailsSaysWhereTheRunStands() = withHermes { _, newGraph, addAgent ->
        val graph = newGraph()
        val agent = addAgent(graph)
        val sid = graph.hub.send(agent, null, "Tidy up Downloads")
        withTimeout(10_000) { graph.hub.live(agent, sid).first { it?.phase == Phase.NEEDS_YOU } }
        // FakeHermes has no stop: it answers 404.
        assertTrue(runCatching { graph.hub.stop(agent, sid) }.isFailure)
        assertEquals(Phase.NEEDS_YOU, graph.hub.live(agent, sid).first()?.phase)
        graph.scope.cancel()
    }

    @Test fun aTaskIsSentEvenIfYouLeaveAtOnce() = withHermes { hermes, newGraph, addAgent ->
        val graph = newGraph()
        val agent = addAgent(graph)
        coroutineScope {
            launch(start = CoroutineStart.UNDISPATCHED) { graph.hub.send(agent, null, "Tidy up Downloads") }.cancel()
        }
        withTimeout(10_000) { graph.hub.allRuns.first { runs -> runs.any { it.turn.phase == Phase.NEEDS_YOU } } }
        assertEquals(1, hermes.runsStarted.size)
        graph.scope.cancel()
    }

    @Test fun aNotificationAnswersOnlyTheQuestionItShowed() = runBlocking {
        val server = MockWebServer()
        val hermes = FakeHermes()
        server.dispatcher = hermes
        server.start()
        try {
            val graph = AppGraph(context, FakeCodec) { Room.inMemoryDatabaseBuilder(it, ChatDb::class.java).build() }
            graph.agents.load()
            val agent = graph.agents.add("Sir SlopALot", server.url("/").toString().trimEnd('/'), null, "test-key")
            val sid = graph.hub.send(agent.id, null, "Tidy up Downloads")
            withTimeout(10_000) { graph.hub.live(agent.id, sid).first { it?.phase == Phase.NEEDS_YOU } }

            assertFalse(graph.hub.approveRequest(agent.id, sid, "ap_old", ApprovalChoice.ONCE))
            assertFalse(graph.hub.approveRequest(agent.id, "other-session", "ap_1", ApprovalChoice.ONCE))
            assertTrue(hermes.approvals.isEmpty())

            assertTrue(graph.hub.approveRequest(agent.id, sid, "ap_1", ApprovalChoice.ONCE))
            val body = hermes.approvals.single()
            assertTrue(body, "\"once\"" in body && "\"ap_1\"" in body)
            // Answered: asking again with the same id does nothing.
            assertFalse(graph.hub.approveRequest(agent.id, sid, "ap_1", ApprovalChoice.DENY))
        } finally {
            server.close()
        }
    }
}
