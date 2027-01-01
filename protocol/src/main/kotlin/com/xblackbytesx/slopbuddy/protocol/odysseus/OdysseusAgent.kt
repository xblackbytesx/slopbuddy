// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.odysseus

import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.agent.AgentAbilities
import com.xblackbytesx.slopbuddy.protocol.agent.AgentClient
import com.xblackbytesx.slopbuddy.protocol.agent.AgentJob
import com.xblackbytesx.slopbuddy.protocol.agent.AgentMessage
import com.xblackbytesx.slopbuddy.protocol.agent.AgentSession
import com.xblackbytesx.slopbuddy.protocol.agent.AgentSessionPage
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalRequest
import com.xblackbytesx.slopbuddy.protocol.agent.ModelOptions
import com.xblackbytesx.slopbuddy.protocol.agent.OngoingRun
import com.xblackbytesx.slopbuddy.protocol.agent.ProviderModels
import com.xblackbytesx.slopbuddy.protocol.agent.RunEvent
import com.xblackbytesx.slopbuddy.protocol.agent.RunImage
import com.xblackbytesx.slopbuddy.protocol.agent.RunModel
import com.xblackbytesx.slopbuddy.protocol.agent.RunRef
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull

/**
 * Odysseus as an [AgentClient] (decision 43). Three things differ from
 * Hermes and are settled here: an approval ends its run and the answer
 * starts the next, a run that is over can only be read back from the saved
 * history, and a send can't safely be repeated.
 */
class OdysseusAgent(
    private val client: OdysseusClient,
    private val signedIn: Boolean,
    /** How long to wait before each look for a send whose answer got lost. */
    private val lookAgainAfter: List<Long> = listOf(800, 2_000, 4_000),
) : AgentClient {
    override val abilities get() = abilities(signedIn)

    /** Streams of runs just started, kept for their first reader: a short run can be over before it is asked for again. */
    private val opened = ConcurrentHashMap<String, OpenRun>()
    /** Runs stopped from here. Their stream just ends, without saying why. */
    private val stopped: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // -- sessions -----------------------------------------------------------------------

    /** Odysseus lists every session at once. */
    override suspend fun sessions(limit: Int, offset: Int): AgentSessionPage =
        if (offset > 0) AgentSessionPage() else AgentSessionPage(client.sessions().map { it.toAgent() })

    /** From the history: the list leaves out sessions nobody wrote in yet. */
    override suspend fun session(id: String): AgentSession = AgentSession(id, title = client.history(id, limit = 1).name?.ifBlank { null })

    override suspend fun createSession(model: RunModel?): AgentSession {
        val (endpoint, name) = route(model)
        return AgentSession(client.createSession(endpoint.id, name).id)
    }

    override suspend fun updateSession(id: String, title: String?, pinned: Boolean?, archived: Boolean?): AgentSession {
        if (title != null) client.renameSession(id, title)
        if (pinned != null) client.setImportant(id, pinned)
        if (archived == true) client.archiveSession(id)
        return client.sessions().firstOrNull { it.id == id }?.toAgent() ?: AgentSession(id, title = title, hidden = archived == true)
    }

    override suspend fun deleteSession(id: String) = try {
        client.deleteSession(id)
    } catch (e: WireError.Server) {
        // Its answer to deleting a starred session, in our words.
        throw if (e.status == 403) WireError.Server(403, null, "Unpin this session first, then delete it.") else e
    }

    override suspend fun messages(sessionId: String): List<AgentMessage> = client.history(sessionId).history.flatMapIndexed { i, m -> m.toAgent(i) }

    // -- runs ---------------------------------------------------------------------------

    override suspend fun startRun(sessionId: String, text: String, model: RunModel?, images: List<RunImage>): String {
        require(images.size <= RunImage.MAX_PER_MESSAGE) { "at most ${RunImage.MAX_PER_MESSAGE} photos" }
        // A second message would cancel work started elsewhere, in the web app for example.
        if (client.isWorking(sessionId)) throw WireError.Server(409, "busy", "The agent is still working in this session. Wait until it's done, or stop it first.")
        val before = client.history(sessionId, limit = 1).total
        val photos = if (images.isEmpty()) emptyList() else client.upload(sessionId, images)
        if (photos.size != images.size) throw WireError.Server(422, null, "The agent couldn't take every photo. Nothing was sent.")
        val fields = buildList {
            add("session" to sessionId)
            add("message" to text)
            addAll(AS_AGENT)
            if (photos.isNotEmpty()) add("attachments" to buildJsonArray { photos.forEach { add(JsonPrimitive(it)) } }.toString())
            if (model != null) {
                add("selected_model" to model.model)
                model.provider?.let { add("selected_endpoint_id" to it) }
            }
        }
        return try {
            keep(client.openRun(*fields.toTypedArray()))
        } catch (e: WireError.Unreachable) {
            // No key makes asking again safe, so look for what the message did instead of repeating it.
            findSent(sessionId, text, before, e)
        }
    }

    /** The run of a send whose answer got lost. Throws [lost] when the message surely never arrived. */
    private suspend fun findSent(sessionId: String, text: String, before: Int, lost: WireError.Unreachable): String {
        var reached = false
        for (wait in lookAgainAfter) {
            delay(wait)
            reached = try {
                if (client.isWorking(sessionId)) return keep(client.resumeRun(sessionId))
                val page = client.history(sessionId, limit = 20)
                val fresh = page.history.takeLast((page.total - before).coerceAtLeast(0))
                if (fresh.any { it.role == "user" && text.trim() in it.text }) return "over-${UUID.randomUUID()}"
                true
            } catch (e: WireError.NotFound) {
                true // Over between the two questions; the history tells at the next look.
            } catch (e: WireError.Unreachable) {
                false
            }
        }
        // A server that took the message but said nothing in time may still be busy with it.
        throw if (reached && lost.cause !is InterruptedIOException) lost else WireError.Unsure(lost)
    }

    private fun keep(run: OpenRun): String {
        val id = run.runId
        if (id == null) {
            run.close()
            throw WireError.Protocol("a run without an id")
        }
        opened.put(id, run)?.close()
        return id
    }

    override fun runEvents(run: RunRef, afterSeq: Long?, onOpen: () -> Unit): Flow<RunEvent> = flow {
        val reader = OdysseusEvents(canAnswer = signedIn)
        var other: String? = null
        try {
            client.events(run.sessionId, opened.remove(run.runId)) { id ->
                if (id != run.runId) {
                    other = id.orEmpty()
                    throw IOException("another run")
                }
                onOpen()
            }.collect { sse ->
                reader.read(sse).forEach { event -> if (afterSeq == null || event.seq!! > afterSeq) emit(event) }
            }
        } catch (e: WireError.NotFound) {
            // Not working anymore: [outcome] reads how it ended.
        } catch (e: WireError.Unreachable) {
            val now = other ?: throw e
            emit(if (now.isNotEmpty() && approvalWasGiven(run.sessionId)) RunEvent.ContinuedIn(null, now) else RunEvent.Completed(null, null))
        }
    }

    /** The newest thing in the session is an approval that got a yes, here or in the web app: what runs now follows from it. */
    private suspend fun approvalWasGiven(sessionId: String): Boolean =
        client.history(sessionId, limit = 5).history.lastOrNull()?.approvalCard?.str("resolved") in APPROVED

    override suspend fun outcome(run: RunRef): RunEvent? {
        if (run.runId in stopped) return RunEvent.Cancelled(null)
        if (client.isWorking(run.sessionId)) return null
        val last = client.history(run.sessionId, limit = 20).history.lastOrNull { it.role == "user" || it.role == "assistant" }
        val card = last?.approvalCard
        val failure = last?.metadata?.obj("failure")?.str("message")
        return when {
            last == null || last.role == "user" -> RunEvent.Failed(null, "The agent stopped before it answered. Its server may have restarted.")
            card != null && last.isWaiting() -> RunEvent.ApprovalRequested(null, approvalRequest(card, canAnswer = signedIn))
            card != null && card.str("resolved") == null -> RunEvent.Failed(null, "It no longer waits for your answer. Ask again to go on.")
            failure != null -> RunEvent.Failed(null, failure)
            last.metadata?.bool("stopped") == true || last.metadata?.bool("cancelled") == true -> RunEvent.Cancelled(null)
            else -> RunEvent.Completed(null, last.text)
        }
    }

    override suspend fun ongoing(sessionId: String): OngoingRun? {
        val working = if (client.isWorking(sessionId)) {
            try {
                client.resumeRun(sessionId).let { it.close(); it.runId }
            } catch (e: WireError.NotFound) {
                null
            }
        } else {
            null
        }
        val history = client.history(sessionId, limit = 20).history
        val asked = history.indexOfLast { it.role == "user" }
        val you = history.getOrNull(asked)
        val last = history.lastOrNull()
        return when {
            working != null -> OngoingRun(working, you?.shownText.orEmpty(), you?.photos ?: 0)
            last == null || !last.isWaiting() || waitingId(last.approvalCard!!) in stopped -> null
            else -> OngoingRun(
                waitingId(last.approvalCard!!), you?.shownText.orEmpty(), you?.photos ?: 0,
                soFar = history.drop(asked + 1).flatMapIndexed { i, m -> m.toAgent(i) },
            )
        }
    }

    /** Stands in for the id of a run that is over, and only its question is left. */
    private fun waitingId(card: JsonObject) = "waiting-${card.str("approval_id")}"

    /**
     * Its approval can still be answered. Odysseus tells a sign-in so; to a
     * token it always says no, so then the ten minutes it waits decide.
     */
    private fun OdysseusMessage.isWaiting(): Boolean {
        val card = approvalCard ?: return false
        if (role != "assistant" || card.str("resolved") != null) return false
        if (signedIn) return card.bool("available") == true
        val asked = odysseusTime(metadata?.str("timestamp")) ?: return false
        return Duration.between(asked, Instant.now()) < WAITS
    }

    override suspend fun answer(run: RunRef, request: ApprovalRequest, choice: ApprovalChoice): RunEvent? {
        val decision = when (choice) {
            ApprovalChoice.ONCE, ApprovalChoice.TASK -> "approve_task"
            ApprovalChoice.SESSION -> "approve"
            ApprovalChoice.DENY -> "deny"
            ApprovalChoice.ALWAYS -> error("Odysseus never offers this")
        }
        check(choice in request.choices) { "not offered" }
        val next = try {
            client.openRun(
                "session" to run.sessionId, *AS_AGENT.toTypedArray(),
                "tool_approval_id" to requireNotNull(request.requestId), "tool_approval_decision" to decision,
            )
        } catch (e: WireError.Server) {
            throw if (e.status == 409) WireError.Server(409, "expired", "It no longer waits for this answer. Ask again to go on.") else e
        }
        if (choice == ApprovalChoice.DENY) {
            next.close()
            return RunEvent.Completed(null, null)
        }
        return RunEvent.ContinuedIn(null, keep(next))
    }

    override suspend fun stop(run: RunRef) {
        if (client.stop(run.sessionId, run.runId)) {
            stopped += run.runId
            return
        }
        // Not working: done already, or waiting for an OK. Then Stop means no.
        val waiting = client.history(run.sessionId, limit = 5).history.lastOrNull()?.takeIf { it.isWaiting() } ?: return
        val card = waiting.approvalCard ?: return
        if (signedIn) answer(run, approvalRequest(card, canAnswer = true), ApprovalChoice.DENY)
        stopped += run.runId
        stopped += waitingId(card)
    }

    override suspend fun steer(run: RunRef, text: String) = error("Odysseus can't be steered")

    // -- models -------------------------------------------------------------------------

    override suspend fun modelOptions(): ModelOptions = coroutineScope {
        val default = async { client.defaultChat() }
        val endpoints = client.models().endpoints
        val current = default.await()
        ModelOptions(
            providers = endpoints.map { ProviderModels(it.id, it.name, isCurrent = it.id == current.endpointId, isUserDefined = true, models = it.models) },
            model = current.model?.ifBlank { null },
            provider = current.endpointId?.ifBlank { null },
        )
    }

    override suspend fun saveModel(sessionId: String, model: RunModel) {
        val (endpoint, name) = route(model)
        client.setSessionModel(sessionId, name, endpoint)
    }

    /** Where [model] runs, or the account's default, or else the first model there is. */
    private suspend fun route(model: RunModel?): Pair<OdysseusEndpointModels, String> {
        val endpoints = client.models().endpoints
        val wanted = model ?: client.defaultChat().let { d -> d.model?.ifBlank { null }?.let { RunModel(it, d.endpointId) } }
        val found = wanted?.let { w -> endpoints.firstOrNull { it.id == w.provider || (w.provider == null && w.model in it.models) }?.let { it to w.model } }
        val first = if (model != null) null else endpoints.firstOrNull { it.models.isNotEmpty() }?.let { it to it.models.first() }
        return found ?: first ?: throw WireError.Server(
            400, null, if (model != null) "The agent no longer has this model. Pick another one." else "The agent has no model to use yet. Add one in Odysseus's settings.",
        )
    }

    // -- scheduled tasks ----------------------------------------------------------------

    /** Odysseus refuses tasks to a token, so for a token there is no scheduler. */
    override suspend fun jobs(): List<AgentJob>? = if (signedIn) client.tasks().map { it.toAgent() } else null

    /**
     * Until you have opened Tasks in the web app, Odysseus switches its
     * built-in tasks back on whenever they are listed. Then this says so,
     * instead of a pause that quietly undoes itself.
     */
    override suspend fun pauseJob(id: String): AgentJob {
        client.pauseTask(id)
        val job = job(id)
        if (job.builtIn && !job.isPaused) {
            throw WireError.Server(409, null, "Odysseus switched this back on. Open Tasks once in Odysseus itself, then pause it again.")
        }
        return job
    }

    override suspend fun resumeJob(id: String): AgentJob { client.resumeTask(id); return job(id) }
    override suspend fun runJob(id: String): AgentJob { client.runTask(id); return job(id) }
    override suspend fun deleteJob(id: String) = client.deleteTask(id)

    /** The answers to an action leave out most of the task. */
    private suspend fun job(id: String): AgentJob =
        client.tasks().firstOrNull { it.id == id }?.toAgent() ?: throw WireError.NotFound("This task is gone.")

    override suspend fun signOut() { if (signedIn) client.signOut() }

    companion object {
        /** The server version these routes were read from. */
        const val CHECKED_VERSION = "1.0.4"

        fun abilities(signedIn: Boolean) = AgentAbilities(steer = false, limited = !signedIn)

        internal val APPROVED = setOf("approve", "approve_task")
        private val WAITS: Duration = Duration.ofMinutes(10)
        /** Web search has to be asked for with every message; the rest is the account's own settings. */
        private val AS_AGENT = listOf("mode" to "agent", "allow_web_search" to "true")
    }
}

internal fun OdysseusSession.toAgent() = AgentSession(
    id = id,
    title = name?.ifBlank { null },
    lastActive = (odysseusTime(lastMessageAt) ?: odysseusTime(updatedAt))?.let { it.toEpochMilli() / 1000.0 },
    pinned = isImportant,
    hidden = archived,
)

internal fun OdysseusTask.toAgent(): AgentJob {
    val target = outputTarget?.ifBlank { null } ?: "session"
    return AgentJob(
        id = id,
        name = name,
        prompt = prompt,
        schedule = scheduleText(),
        zone = if (triggerType == null || triggerType == "schedule") timezone?.ifBlank { null } ?: "UTC" else null,
        state = when {
            lastRunStatus == "queued" || lastRunStatus == "running" -> AgentJob.State.RUNNING
            status == "completed" -> AgentJob.State.DONE
            status == "paused" -> AgentJob.State.PAUSED
            lastRunStatus == "error" -> AgentJob.State.FAILED
            else -> AgentJob.State.SCHEDULED
        },
        isPaused = status == "paused",
        nextRunAt = nextRun.takeIf { status == "active" },
        lastRunAt = lastRun,
        lastError = lastRunResult.takeIf { lastRunStatus == "error" },
        lastResult = lastRunResult?.takeIf { lastRunStatus == "success" && it.isNotBlank() },
        deliverTargets = if (target == "none") emptyList() else listOf(target),
        resultSessionId = sessionId?.takeIf { it.isNotBlank() && lastRun != null && target != "none" },
        builtIn = isBuiltin,
        allowIn = if (needsPermission) "Odysseus" else null,
    )
}

/** As a cron pattern where it has one, so it is put in words like any other agent's schedule. */
private fun OdysseusTask.scheduleText(): String? {
    when (triggerType) {
        "webhook" -> return "When its web address is called"
        "event" -> {
            val (one, many) = EVENTS[triggerEvent] ?: return "After something happens in Odysseus"
            val n = triggerCount ?: 1
            return if (n <= 1) "After every $one" else "After every $n $many"
        }
    }
    if (schedule == "cron") return cronExpression
    val (hour, minute) = scheduledTime?.split(':')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size >= 2 } ?: return schedule
    return when (schedule) {
        "daily" -> "$minute $hour * * *"
        "weekly" -> "$minute $hour * * ${((scheduledDay ?: 0) + 1) % 7}"
        "monthly" -> "$minute $hour ${scheduledDay ?: 1} * *"
        else -> schedule
    }
}

private val EVENTS = mapOf(
    "session_created" to ("new chat" to "new chats"),
    "message_sent" to ("message you send" to "messages you send"),
    "document_created" to ("new document" to "new documents"),
    "memory_added" to ("new memory" to "new memories"),
    "research_completed" to ("research report" to "research reports"),
    "email_received" to ("new email" to "new emails"),
    "skill_added" to ("new skill" to "new skills"),
)

internal val OdysseusMessage.photos: Int get() = metadata?.objects("attachments").orEmpty().count { it.str("mime").orEmpty().startsWith("image/") }

/** Without the note Odysseus puts in place of a photo sent without words. */
internal val OdysseusMessage.shownText: String get() = if (MEDIA_NOTE.matches(text)) "" else text

private val MEDIA_NOTE = Regex("\\[\\d+ media attachments? omitted from history view]")

/** One saved answer holds its steps, its thinking and its text; the transcript wants them apart. */
internal fun OdysseusMessage.toAgent(index: Int): List<AgentMessage> {
    val id = (metadata?.get("_db_id") as? JsonPrimitive)?.contentOrNull ?: "#$index"
    if (role == "user") return listOf(AgentMessage(id, AgentMessage.Role.USER, shownText, photos))
    if (role != "assistant") return listOf(AgentMessage(id, AgentMessage.Role.OTHER, text))
    val steps = toolEvents.mapIndexed { i, e -> "$id:$i" to e }
    return buildList {
        val thinking = metadata?.str("thinking")?.ifBlank { null }
        if (thinking != null || steps.isNotEmpty()) {
            val calls = steps.map { (callId, e) -> AgentMessage.ToolCall(callId, e.str("tool") ?: "tool", e.str("command")?.ifBlank { null }) }
            add(AgentMessage("$id:steps", AgentMessage.Role.AGENT, "", thinking = thinking, toolCalls = calls))
        }
        steps.forEach { (callId, e) ->
            // A step that asked first holds a note about the question, not a result.
            val card = e.obj("ask_user")
            val result = when {
                card == null -> e.str("output").orEmpty()
                !card.isApproval || card.str("resolved") in OdysseusAgent.APPROVED -> ""
                card.str("resolved") == "deny" -> "You didn't allow this."
                else -> "Not run: it asked first."
            }
            add(AgentMessage("$callId:result", AgentMessage.Role.TOOL, result, toolName = e.str("tool"), toolCallId = callId))
        }
        val question = steps.mapNotNull { (_, e) -> e.obj("ask_user") }.lastOrNull { !it.isApproval }?.let(::optionsText)
        add(AgentMessage(id, AgentMessage.Role.AGENT, listOfNotNull(text.ifBlank { null }, question).joinToString("\n\n")))
    }
}
