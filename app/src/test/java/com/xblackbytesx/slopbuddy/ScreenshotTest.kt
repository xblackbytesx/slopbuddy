// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.navigation3.runtime.NavKey
import androidx.room.Room
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.xblackbytesx.slopbuddy.data.AgentKind
import com.xblackbytesx.slopbuddy.data.LocalNetwork
import com.xblackbytesx.slopbuddy.data.ServerKind
import com.xblackbytesx.slopbuddy.data.SignIn
import com.xblackbytesx.slopbuddy.data.chat.ChatDb
import com.xblackbytesx.slopbuddy.data.chat.ChatStore
import com.xblackbytesx.slopbuddy.data.chat.MessageRow
import com.xblackbytesx.slopbuddy.share.Photo
import com.xblackbytesx.slopbuddy.share.ShareIn
import com.xblackbytesx.slopbuddy.ui.AddAgentKey
import com.xblackbytesx.slopbuddy.ui.AgentKey
import com.xblackbytesx.slopbuddy.ui.BackupKey
import com.xblackbytesx.slopbuddy.ui.HomeKey
import com.xblackbytesx.slopbuddy.ui.SettingsKey
import com.xblackbytesx.slopbuddy.ui.ShareKey
import com.xblackbytesx.slopbuddy.ui.SlopBuddyRoot
import com.xblackbytesx.slopbuddy.ui.theme.SlopBuddyTheme
import com.xblackbytesx.slopbuddy.ui.theme.ThemeMode
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The real app (root, navigation, hub, OkHttp, SSE) against a fake Hermes,
 * captured as pictures (build/screenshots, or -PslopbuddyScreenshots).
 * Doubles as the end-to-end test: connect, browse, start a run, get asked.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], qualifiers = "w400dp-h880dp-xxhdpi", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private val out = File(System.getProperty("slopbuddy.screenshots") ?: "build/screenshots").apply { mkdirs() }
    private val server = MockWebServer()
    private val hermes = FakeHermes()
    private val convergeServer = MockWebServer()
    private val converge = FakeConverge()
    private lateinit var graph: AppGraph

    @Before fun start() {
        server.dispatcher = hermes
        server.start()
        convergeServer.dispatcher = converge
        convergeServer.start()
        val context = RuntimeEnvironment.getApplication()
        context.noBackupFilesDir.listFiles()?.forEach { it.delete() }
        context.getSharedPreferences("prefs", 0).edit().clear().commit()
        graph = AppGraph(context, FakeCodec) { Room.inMemoryDatabaseBuilder(it, ChatDb::class.java).build() }
    }

    @After fun stop() {
        server.close()
        convergeServer.close()
    }

    private fun url() = server.url("/").toString().trimEnd('/')

    private fun addAgents() = runBlocking {
        graph.agents.load()
        graph.agents.add("Sir SlopALot", url(), null, "test-key")
        graph.agents.add("Household", "https://hermes-partner-api.example.org", null, "other")
    }

    private fun show(
        theme: ThemeMode = ThemeMode.LIGHT,
        trueBlack: Boolean = false,
        start: List<NavKey> = listOf(HomeKey),
        picks: ((ActivityResultContract<*, *>) -> Any?)? = null,
    ) {
        graph.prefs.setTheme(theme)
        graph.prefs.setTrueBlack(trueBlack)
        rule.setContent {
            if (picks == null) {
                SlopBuddyTheme(theme, trueBlack) { SlopBuddyRoot(graph, start) }
            } else {
                // Android's file pickers can't run here: answer them with real files instead.
                val owner = remember {
                    object : ActivityResultRegistryOwner {
                        override val activityResultRegistry = object : ActivityResultRegistry() {
                            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                                dispatchResult(requestCode, picks(contract))
                            }
                        }
                    }
                }
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    SlopBuddyTheme(theme, trueBlack) { SlopBuddyRoot(graph, start) }
                }
            }
        }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File(out, "$name.png").path)
    }

    private fun waitForText(text: String, timeout: Long = 10_000) =
        rule.waitUntilAtLeastOneExists(hasText(text, substring = true), timeout)

    /**
     * Waits for app state that only changes once the main thread runs its
     * queued work. Under Robolectric the test owns the main thread, and a
     * plain `rule.waitUntil` mostly sleeps, so that work can stay queued
     * until the timeout (it did on GitHub's slower runner). Letting the
     * main thread idle between checks lets it finish.
     */
    private fun waitForApp(timeout: Long = 10_000, what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeout
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("Timed out after $timeout ms waiting for $what")
            rule.waitForIdle()
            Thread.sleep(20)
        }
    }

    @Test fun emptyHome() {
        runBlocking { graph.agents.load() }
        show()
        waitForText("Your agents live here")
        shot("home-empty")
    }

    @Test fun agentsChatsAndSession() {
        addAgents()
        show()
        waitForText("Household")
        shot("home-agents")

        rule.onNodeWithText("Chats").performClick()
        waitForText("Chats live here")
        shot("chats-empty")
        rule.onNodeWithText("Agents").performClick()

        rule.onNodeWithText("Sir SlopALot").performClick()
        waitForText("Watering schedule")
        shot("agent")

        rule.onNodeWithText("Weekend in Ghent").performClick()
        waitForText("Back on the 15:12 train")
        shot("session")
    }

    @Test fun liveRunAsksFirst() {
        addAgents()
        show()
        waitForText("Sir SlopALot")
        rule.onNodeWithText("Sir SlopALot").performClick()
        waitForText("New session")
        rule.onNodeWithText("New session").performClick()
        waitForText("What should Sir SlopALot do?")
        shot("session-new")

        rule.onNode(hasSetTextAction()).performTextInput("My Downloads folder is huge, can you tidy it up?")
        rule.onNodeWithContentDescription("Send").performClick()
        waitForText("asks first")
        rule.waitForIdle()
        captureScreenRoboImage(File(out, "session-approval.png").path)
        assertEquals(1, hermes.runsStarted.size)
        assertTrue(hermes.runsStarted.single().contains("\"session_id\":\"s_new\""))
    }

    /** What couldn't be sent is back in the box, not lost. */
    @Test fun aRefusedMessageReturnsToTheBox() {
        hermes.refuseRuns = true
        addAgents()
        show()
        waitForText("Sir SlopALot")
        rule.onNodeWithText("Sir SlopALot").performClick()
        waitForText("Weekend in Ghent")
        rule.onNodeWithText("Weekend in Ghent").performClick()
        waitForText("Back on the 15:12 train")
        rule.onNode(hasSetTextAction()).performTextInput("And a hotel?")
        rule.onNodeWithContentDescription("Send").performClick()
        val box = hasSetTextAction() and hasText("And a hotel?")
        waitForApp(what = "the words to come back") { rule.onAllNodes(box).fetchSemanticsNodes().isNotEmpty() }
        waitForText("Too many runs")
        assertTrue(hermes.runsStarted.isEmpty())
    }

    /** Decision 20: chats outlive the server they were with. */
    @Test fun chatsStayReadableWithoutAServer() {
        val server = addConverge()
        runBlocking { assertTrue(graph.removeServer(server)) }
        show()
        rule.onNodeWithText("Chats").performClick()
        waitForText("Night train to Vienna")
        waitForText("Add a server")
        rule.onNodeWithText("Night train to Vienna").performClick()
        waitForText("Nightjet")
    }

    @Test fun sessionModelSwitch() {
        addAgents()
        show()
        waitForText("Sir SlopALot")
        rule.onNodeWithText("Sir SlopALot").performClick()
        waitForText("Weekend in Ghent")
        rule.onNodeWithText("Weekend in Ghent").performClick()
        waitForText("Default · qwen3-30b-a3b")
        rule.onNodeWithText("Default · qwen3-30b-a3b").performClick()
        waitForText("Model for this session")
        waitForText("claude-sonnet-5.5")
        rule.waitForIdle()
        captureScreenRoboImage(File(out, "session-models.png").path)

        rule.onNodeWithText("claude-sonnet-5.5").performClick()
        rule.waitUntilDoesNotExist(hasText("Model for this session"), 5_000)
        waitForText("claude-sonnet-5.5")
        rule.waitUntil(5_000) { hermes.modelLocks.isNotEmpty() }
        assertEquals("""{"model":"anthropic/claude-sonnet-5.5","provider":"openrouter"}""", hermes.modelLocks.single())

        rule.onNode(hasSetTextAction()).performTextInput("And which hotel near the Graslei?")
        rule.onNodeWithContentDescription("Send").performClick()
        waitForApp(what = "the run to start") { hermes.runsStarted.isNotEmpty() }
        val run = hermes.runsStarted.single()
        assertTrue(run, run.contains("\"model\":\"anthropic/claude-sonnet-5.5\"") && run.contains("\"provider\":\"openrouter\""))
    }

    @Test fun scheduledJobs() {
        addAgents()
        show()
        waitForText("Sir SlopALot")
        rule.onNodeWithText("Sir SlopALot").performClick()
        waitForText("2 of 3 active")
        rule.onNodeWithText("Scheduled").performClick()
        waitForText("Ghent train prices")
        waitForText("IMAP login failed")
        rule.onNodeWithText("Ghent train prices").performClick()
        waitForText("Results go to Telegram.")
        shot("scheduled")

        rule.onAllNodesWithText("Pause")[0].performClick()
        rule.waitUntil(5_000) { FakeHermes.JOB_TRAIN in hermes.pausedJobs }
        rule.onAllNodesWithText("Run now")[1].performClick()
        rule.waitUntil(5_000) { hermes.jobsRun.isNotEmpty() }
        assertEquals(FakeHermes.JOB_DIGEST, hermes.jobsRun.single())

        rule.onAllNodesWithContentDescription("Delete job")[2].performClick()
        waitForText("Delete “Tidy Downloads”?")
        rule.onNodeWithText("Delete").performClick()
        rule.waitUntilDoesNotExist(hasText("Tidy Downloads"), 5_000)
        assertEquals(setOf(FakeHermes.JOB_BACKUP), hermes.deletedJobs.toSet())
    }

    @Test fun noSchedulerHidesTheCard() {
        hermes.noScheduler = true
        addAgents()
        show()
        waitForText("Sir SlopALot")
        rule.onNodeWithText("Sir SlopALot").performClick()
        waitForText("Watering schedule")
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Scheduled").fetchSemanticsNodes().isEmpty())
    }

    /** Decision 35: a session started here stays a transcript once its run is done. */
    @Test fun newSessionKeepsItsTranscriptAfterTheRun() {
        hermes.finishRuns = true
        addAgents()
        show()
        waitForText("Sir SlopALot")
        rule.onNodeWithText("Sir SlopALot").performClick()
        waitForText("New session")
        rule.onNodeWithText("New session").performClick()
        waitForText("What should Sir SlopALot do?")
        rule.onNode(hasSetTextAction()).performTextInput("Which model are you on?")
        rule.onNodeWithContentDescription("Send").performClick()
        // The run ends, the transcript reloads and the live turn is cleared.
        waitForText("through Converge")
        waitForApp(what = "the finished run to be cleared") { runBlocking { graph.hub.allRuns.first() }.isEmpty() }
        waitForText("through Converge")
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("What should Sir SlopALot do?").fetchSemanticsNodes().isEmpty())
    }

    /** Decisions 36 and 37: a shared link and photo, sent to a new session as one message. */
    @Test fun shareAPhotoToANewSession() {
        addAgents()
        val photo = File(RuntimeEnvironment.getApplication().cacheDir, "leaf.jpg").also { f ->
            val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).apply {
                drawColor(Color.rgb(226, 232, 214))
                drawCircle(800f, 600f, 420f, Paint().apply { color = Color.rgb(96, 140, 72) })
            }
            f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        val draft = graph.drafts.create(ShareIn("Pothos care guide\nhttps://example.org/pothos", listOf(Uri.fromFile(photo)), 0))
        show(start = listOf(HomeKey, ShareKey(draft)))
        waitForText("Send to…")
        waitForText("Location and camera details are removed")
        waitForApp(what = "the photo to be prepared") { graph.drafts.current(draft)?.preparing == 0 }
        waitForText("Couldn't load Household's sessions")
        waitForText("Weekend in Ghent")
        rule.waitForIdle()
        shot("share")

        rule.onAllNodesWithText("New session")[0].performClick()
        waitForText("Pothos care guide")
        waitForApp(what = "the draft to be taken") { graph.drafts.current(draft) == null }
        rule.onNode(hasSetTextAction()).performTextInput("\nIs mine getting too much sun? ")
        rule.waitForIdle()
        shot("share-composer")

        rule.onNodeWithContentDescription("Send").performClick()
        waitForApp(what = "the run to start") { hermes.runsStarted.isNotEmpty() }
        val run = hermes.runsStarted.single()
        assertTrue(run, "\"type\":\"image_url\"" in run && "data:image/jpeg;base64," in run)
        assertTrue(run, "Pothos care guide" in run && "too much sun" in run)
        assertTrue("the share's text never sent by itself", hermes.runsStarted.size == 1)
    }

    @Test fun darkTheme() {
        addAgents()
        show(ThemeMode.DARK)
        waitForText("Sir SlopALot")
        rule.onNodeWithText("Sir SlopALot").performClick()
        waitForText("Weekend in Ghent")
        rule.onNodeWithText("Weekend in Ghent").performClick()
        waitForText("Back on the 15:12 train")
        shot("session-dark")
    }

    /** A Converge server and a few earlier chats, as if used for a while. */
    private fun addConverge() = runBlocking {
        graph.servers.load()
        val id = graph.servers.add("Converge", ServerKind.CONVERGE, convergeServer.url("/v1").toString().trimEnd('/'), "converge-key").id
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        val earlier = listOf(
            Triple("sous-chef", "Sous-chef", "Risotto with leftover leeks") to "Soften the leeks slowly in butter first; they carry the whole dish.",
            Triple("local/qwen3-30b-a3b", null, "Explain ZFS ARC sizing") to "The ARC grows into free memory and gives it back under pressure.",
            Triple("trip-planner", "Trip planner", "Night train to Vienna") to "The Nightjet leaves Brussels at 19:03 on Mondays, Wednesdays and Fridays.",
        )
        // The same windows FakeConverge reports for these models.
        val windows = mapOf("sous-chef" to 32768, "local/qwen3-30b-a3b" to 40960, "trip-planner" to 131072)
        earlier.forEachIndexed { i, (meta, answer) ->
            val store = ChatStore(graph.chatDb, graph.chats.photoDir, clock = { now - (i + 1) * day })
            val window = windows.getValue(meta.first)
            val chat = store.create(id, meta.first, meta.second, window, meta.third)
            store.saveAnswer(chat, answer, null, meta.first, MessageRow.DONE, null, 4000, window)
        }
        id
    }

    @Test fun chatsListSearchAndNewChat() {
        addConverge()
        show()
        rule.onNodeWithText("Chats").performClick()
        waitForText("Night train to Vienna")
        shot("chats-home")

        rule.onNode(hasSetTextAction()).performTextInput("butter")
        waitForText("Soften the leeks")
        shot("chats-search")
        rule.onNodeWithContentDescription("Clear search").performClick()

        rule.onNodeWithText("New chat").performClick()
        waitForText("Plans train trips")
        rule.waitForIdle()
        captureScreenRoboImage(File(out, "chat-picker.png").path)
        rule.onNodeWithText("Trip planner").performClick()
        waitForText("Say hello to Trip planner")

        rule.onNode(hasSetTextAction()).performTextInput("Cheapest way to Ghent for a weekend? We are two.")
        rule.onNodeWithContentDescription("Send").performClick()
        waitForText("Korenmarkt")
        waitForText("Weekend trains to Ghent")
        // The end of the newest answer is on screen, not below it (decision 31).
        rule.onNodeWithText("Korenmarkt", substring = true).assertIsDisplayed()
        shot("chat")
        assertTrue("include_usage", converge.requests.first().contains("\"include_usage\":true"))
    }

    private fun picture(name: String, color: Int): Photo {
        val f = File(graph.drafts.photoDir, "$name.jpg").apply { parentFile!!.mkdirs() }
        val bitmap = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.rgb(232, 228, 216))
            drawCircle(600f, 450f, 330f, Paint().apply { this.color = color })
        }
        f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        return Photo(f.path, "image/jpeg", 1200, 900)
    }

    /** Decision 38: a chat keeps its photos; an older one is no longer sent and can be sent again. */
    @Test fun chatWithPhotos() {
        val serverId = addConverge()
        val chat = runBlocking {
            val store = graph.chats
            val id = store.create(serverId, "trip-planner", "Trip planner", 131072, "Is this leaf too yellow?", listOf(picture("leaf", Color.rgb(170, 160, 60))))
            store.saveAnswer(id, "A little: the yellow edges usually mean too much water.", null, "trip-planner", MessageRow.DONE, null, 3000, 131072)
            store.addYours(id, "How often should I water it then?")
            store.saveAnswer(id, "Once the top two centimeters of soil are dry, about weekly.", null, "trip-planner", MessageRow.DONE, null, 3200, 131072)
            store.addYours(id, "And how much light?")
            store.saveAnswer(id, "Bright, indirect light. Keep it out of the afternoon sun.", null, "trip-planner", MessageRow.DONE, null, 3400, 131072)
            store.addYours(id, "Is this pot big enough?", listOf(picture("pot", Color.rgb(176, 98, 64))))
            store.saveAnswer(id, "It is snug; repot in spring into one size up.", null, "trip-planner", MessageRow.DONE, null, 3600, 131072)
            id
        }
        show()
        rule.onNodeWithText("Chats").performClick()
        waitForText("Is this leaf too yellow?")
        rule.onAllNodesWithText("Is this leaf too yellow?")[0].performClick()
        waitForText("repot in spring")
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("No longer sent"))
        rule.waitForIdle()
        shot("chat-photos")

        val sendAgain = SemanticsMatcher("click label Send again") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Send again" }
        rule.onAllNodes(sendAgain)[0].performClick()
        waitForText("Send this photo again?")
        rule.onNodeWithText("Add to message").performClick()
        waitForApp(what = "the copy in the message box") { rule.onAllNodesWithContentDescription("Remove photo").fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasSetTextAction()).performTextInput("Here it is again, a week later.")
        rule.onNodeWithContentDescription("Send").performClick()
        waitForApp(what = "the chat request") { converge.requests.any { "a week later" in it } }
        val body = converge.requests.last { "a week later" in it }
        assertTrue("the photo sent again goes along", "data:image/jpeg;base64," in body)
        assertTrue("its first copy is still a note", "no longer attached" in body)
        assertEquals(3, runBlocking { graph.chatDb.dao().photosNow(chat) }.size)
    }

    /** Decision 39: a backup made on the Backups screen opens and restores on the Restore screen. */
    @Test fun backupAndRestore() {
        addAgents()
        addConverge()
        graph.confirmIdentity = { _, _, _ -> true }
        val file = File(RuntimeEnvironment.getApplication().cacheDir, "slopbuddy-test.slopbak")
        show(start = listOf(HomeKey, SettingsKey, BackupKey), picks = { contract ->
            when (contract) {
                is ActivityResultContracts.CreateDocument -> Uri.fromFile(file)
                is ActivityResultContracts.OpenDocument -> Uri.fromFile(file)
                else -> null
            }
        })
        waitForText("Back up now")
        rule.onNodeWithText("Suggest one").performClick()
        rule.onNodeWithContentDescription("Show passphrase").performClick()
        waitForText("Strong.")
        rule.waitForIdle()
        shot("backup")

        val field = rule.onNode(hasSetTextAction() and hasText("Passphrase", substring = true))
        field.performTextClearance()
        field.performTextInput("pothos on the windowsill")
        rule.onNodeWithText("Choose where to save…").performClick()
        waitForApp(timeout = 30_000, what = "the backup to be saved") { rule.onAllNodesWithText("Saved.", substring = true).fetchSemanticsNodes().isNotEmpty() }
        waitForText("2 agents, 1 chat server")
        assertTrue("written, encrypted", file.length() > 100 && !String(file.readBytes(), Charsets.ISO_8859_1).contains("test-key"))

        rule.onNodeWithContentDescription("Back").performClick()
        waitForText("Restore")
        rule.onNode(hasText("Restore") and hasClickAction()).performScrollTo().performClick()
        waitForText("Choose a backup file…")
        rule.onNodeWithText("Choose a backup file…").performClick()
        waitForApp(what = "the picked file") { rule.onAllNodesWithText("slopbuddy-test.slopbak").fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasSetTextAction()).performTextInput("pothos on the windowsill")
        rule.onNodeWithText("Open").performClick()
        waitForApp(timeout = 30_000, what = "the backup to open") { rule.onAllNodesWithText("What to restore").fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        shot("restore")

        rule.onNodeWithText("Chats").performClick()
        rule.onNode(hasText("Restore") and hasClickAction()).performScrollTo().performClick()
        waitForApp(timeout = 30_000, what = "the restore") { rule.onAllNodesWithText("Restored").fetchSemanticsNodes().isNotEmpty() }
        waitForText("keys included")
    }

    @Test fun chatDark() {
        addConverge()
        show(ThemeMode.DARK)
        rule.onNodeWithText("Chats").performClick()
        waitForText("Night train to Vienna")
        rule.onNodeWithText("Night train to Vienna").performClick()
        waitForText("Nightjet")
        rule.onNode(hasSetTextAction()).performTextInput("And the way back on Sunday?")
        rule.onNodeWithContentDescription("Send").performClick()
        waitForText("Korenmarkt")
        rule.onNodeWithText("Thinking", substring = true).performClick()
        waitForText("Prices drop")
        shot("chat-dark")
    }

    @Test fun trueBlack() {
        addAgents()
        addConverge()
        show(ThemeMode.DARK, trueBlack = true)
        waitForText("Sir SlopALot")
        shot("home-black")
        rule.onNodeWithText("Sir SlopALot").performClick()
        waitForText("Weekend in Ghent")
        rule.onNodeWithText("Weekend in Ghent").performClick()
        waitForText("Back on the 15:12 train")
        shot("session-black")
    }

    @Test fun chatTrueBlack() {
        addConverge()
        show(ThemeMode.DARK, trueBlack = true)
        rule.onNodeWithText("Chats").performClick()
        waitForText("Night train to Vienna")
        rule.onNodeWithText("Night train to Vienna").performClick()
        waitForText("Nightjet")
        rule.onNode(hasSetTextAction()).performTextInput("And the way back on Sunday?")
        rule.onNodeWithContentDescription("Send").performClick()
        waitForText("Korenmarkt")
        rule.onNodeWithText("Thinking", substring = true).performClick()
        waitForText("Prices drop")
        shot("chat-black")
    }

    @Test fun addServerScreen() {
        runBlocking { graph.servers.load() }
        show()
        rule.onNodeWithText("Chats").performClick()
        waitForText("Add a server")
        rule.onNodeWithText("Add a server").performClick()
        waitForText("Where your models live")
        shot("add-server")
    }

    @Test fun connectScreenAndSettings() {
        runBlocking { graph.agents.load() }
        show()
        waitForText("Connect an agent")
        rule.onNodeWithText("Connect an agent").performClick()
        waitForText("One you run yourself.")
        shot("connect")
    }

    /** Signing in to Odysseus through the real form, a question, and a wide yes that says so (decision 43). */
    @Test fun odysseusFromSignInToApproval() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(LocalNetwork.PERMISSION)
        val odysseus = FakeOdysseus()
        val ody = MockWebServer().apply { dispatcher = odysseus; start() }
        try {
            runBlocking { graph.agents.load() }
            show(start = listOf(HomeKey, AddAgentKey))
            waitForText("One you run yourself.")
            rule.onNodeWithText("Odysseus").performClick()
            rule.onNodeWithText("API token").performClick()
            waitForText("A limited agent")
            shot("connect-odysseus-token")
            rule.onNodeWithText("Sign in").performClick()
            waitForText("The full agent")
            shot("connect-odysseus")
            rule.onNode(hasSetTextAction() and hasText("Address")).performTextInput(ody.url("/").toString().trimEnd('/'))
            rule.onNode(hasSetTextAction() and hasText("User name")).performScrollTo().performTextInput("anna")
            rule.onNode(hasSetTextAction() and hasText("Password")).performScrollTo().performTextInput(FakeOdysseus.PASSWORD)
            rule.onNode(hasText("Connect") and hasClickAction()).performClick()
            waitForText("Signed in as anna until")
            waitForText("Dinner with Anna")
            shot("agent-odysseus")

            rule.onNodeWithText("New session").performClick()
            waitForText("What should Sir SlopALot do?")
            rule.onNode(hasSetTextAction()).performTextInput("Mail Anna that Friday works")
            rule.onNodeWithContentDescription("Send").performClick()
            waitForText("Allow for this task")
            rule.waitForIdle()
            captureScreenRoboImage(File(out, "session-approval-odysseus.png").path)
            assertTrue(rule.onAllNodesWithText("Allow once").fetchSemanticsNodes().isEmpty())
            rule.onNodeWithText("Allow for this task").performClick()
            waitForText("Anna has your mail.")
            assertEquals("approve_task", odysseus.posts.last()["tool_approval_decision"])
        } finally {
            ody.close()
        }
    }

    /** Odysseus's tasks on the same Scheduled screen (decisions 34 and 43). */
    @Test fun odysseusScheduled() {
        val odysseus = FakeOdysseus()
        val ody = MockWebServer().apply { dispatcher = odysseus; start() }
        try {
            odysseus.signIns += "sess"
            val agent = runBlocking {
                graph.agents.load()
                graph.agents.add("Penelope", ody.url("/").toString().trimEnd('/'), null, "sess", AgentKind.ODYSSEUS, SignIn("anna", System.currentTimeMillis() + 86_400_000))
            }
            show(start = listOf(HomeKey, AgentKey(agent.id)))
            waitForText("1 of 2 active")
            rule.onNodeWithText("Scheduled").performClick()
            waitForText("Waiting for your OK. Allow it in Odysseus, under Tasks.")
            rule.onNodeWithText("Morning news").performClick()
            waitForText("Snow in the east")
            waitForText("Built in")
            shot("scheduled-odysseus")
            // The built-in one can't be deleted, and the one without permission can't be run.
            assertEquals(2, rule.onAllNodesWithContentDescription("Delete job").fetchSemanticsNodes().size)
            rule.onAllNodesWithText("Pause")[0].performClick()
            rule.waitUntil(5_000) { "POST/t_news/pause" in odysseus.taskActions }
            waitForText("Open results")
            rule.onNodeWithText("Open results").performClick()
            waitForText("Dinner with Anna")
        } finally {
            ody.close()
        }
    }

    /** What an agent can't do is hidden or said, and an ended sign-in offers the way back (decision 43). */
    @Test fun odysseusLimitedAndSignedOut() {
        val odysseus = FakeOdysseus()
        val ody = MockWebServer().apply { dispatcher = odysseus; start() }
        try {
            val url = ody.url("/").toString().trimEnd('/')
            val limited = runBlocking {
                graph.agents.load()
                graph.agents.add("Ended", url, null, "gone", AgentKind.ODYSSEUS, SignIn("anna", System.currentTimeMillis() + 86_400_000))
                graph.agents.add("Penelope", url, null, FakeOdysseus.TOKEN, AgentKind.ODYSSEUS)
            }
            odysseus.askInWebApp("Mail Anna that Friday works")
            show(start = listOf(HomeKey, AgentKey(limited.id)))
            waitForText("Limited: connected with a token")
            waitForText("Dinner with Anna")
            shot("agent-limited")
            rule.onNodeWithText("Dinner with Anna").performClick()
            waitForText("Answer this in Odysseus")
            rule.waitForIdle()
            captureScreenRoboImage(File(out, "session-limited-question.png").path)
            assertTrue(rule.onAllNodesWithText("Don't allow").fetchSemanticsNodes().isEmpty())
        } finally {
            ody.close()
        }
    }

    @Test fun odysseusSignInAgain() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(LocalNetwork.PERMISSION)
        val odysseus = FakeOdysseus()
        val ody = MockWebServer().apply { dispatcher = odysseus; start() }
        try {
            val url = ody.url("/").toString().trimEnd('/')
            val agent = runBlocking {
                graph.agents.load()
                graph.agents.add("Penelope", url, null, "gone", AgentKind.ODYSSEUS, SignIn("anna", System.currentTimeMillis() + 86_400_000))
            }
            show(start = listOf(HomeKey, AgentKey(agent.id)))
            waitForText("You're signed out")
            shot("agent-signed-out")
            rule.onNodeWithText("Sign in again").performClick()
            waitForText("Use the same account")
            rule.onNode(hasSetTextAction() and hasText("Password")).performTextInput(FakeOdysseus.PASSWORD)
            rule.onNode(hasText("Sign in") and hasClickAction() and !isSelectable()).performClick()
            waitForText("Signed in as anna until")
            waitForText("Dinner with Anna")
        } finally {
            ody.close()
        }
    }

    /** The license notice, every component, and the full AGPL text (decision 41). */
    @Test fun licenses() {
        runBlocking { graph.agents.load() }
        show(start = listOf(HomeKey, SettingsKey))
        rule.onNode(hasText("Licenses") and hasClickAction()).performScrollTo().performClick()
        waitForText("Copyright (C) 2026 xblackbytesx")
        waitForText("WITHOUT ANY WARRANTY")
        shot("licenses")
        rule.onNodeWithText("Read the license").performClick()
        waitForText("GNU AFFERO GENERAL PUBLIC LICENSE")
        shot("license-agpl")
    }
}
