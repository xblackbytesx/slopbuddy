// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

@file:OptIn(ExperimentalCoroutinesApi::class)

package com.xblackbytesx.slopbuddy.agents

import com.xblackbytesx.slopbuddy.data.Agent
import com.xblackbytesx.slopbuddy.data.AgentStore
import com.xblackbytesx.slopbuddy.data.JsonFile
import com.xblackbytesx.slopbuddy.data.SessionModels
import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.hermes.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.hermes.ApprovalRequest
import com.xblackbytesx.slopbuddy.protocol.hermes.HermesClient
import com.xblackbytesx.slopbuddy.protocol.hermes.HermesEndpoint
import com.xblackbytesx.slopbuddy.protocol.hermes.RunEvent
import com.xblackbytesx.slopbuddy.protocol.hermes.RunImage
import com.xblackbytesx.slopbuddy.protocol.hermes.RunModel
import com.xblackbytesx.slopbuddy.protocol.hermes.RunStatus
import com.xblackbytesx.slopbuddy.security.SecretUnavailable
import com.xblackbytesx.slopbuddy.share.Photo
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/** What an agent's portrait shows (decision 11). */
enum class Activity { IDLE, WORKING, NEEDS_YOU }

/** A run as the notifications see it (decision 28). */
data class LiveRun(val agentId: String, val sessionId: String, val turn: LiveTurn)

/** A finished run, so a session screen knows to reload its transcript. */
data class RunFinished(val agentId: String, val sessionId: String)

/**
 * Owns every live agent run for the whole process (decision 15). Screens
 * only watch; leaving a screen, or the app, never stops the agent. A run's
 * id is written to disk when it starts, so after the process dies the run
 * is picked up again and replayed from Hermes's backlog.
 */
class AgentHub(
    private val store: AgentStore,
    private val http: OkHttpClient,
    private val openKey: (sealed: ByteArray, aad: String) -> String,
    private val scope: CoroutineScope,
    dir: File,
    /** Emits when the network comes back, to cut a reconnect wait short. */
    private val networkAvailable: Flow<Unit>,
    /** Each session's picked model, sent with every run (decision 33). */
    val sessionModels: SessionModels = SessionModels(dir),
) {
    /** A client and the agent it was made for: one made for an older key or address is never used again. */
    private class Connected(val agent: Agent, val client: HermesClient)

    private val clients = ConcurrentHashMap<String, Connected>()
    private val runs = MutableStateFlow<Map<String, MutableStateFlow<LiveTurn>>>(emptyMap())
    private val jobs = ConcurrentHashMap<String, Job>()
    private val finished = MutableSharedFlow<RunFinished>(extraBufferCapacity = 16)
    private val activeFile = JsonFile(File(dir, "active-runs.json"), ListSerializer(ActiveRun.serializer()))
    private val activeMutex = Mutex()

    val agents: StateFlow<List<Agent>?> get() = store.agents
    val runFinished: SharedFlow<RunFinished> = finished.asSharedFlow()

    /** Opens the key off the main thread: the phone's security chip takes its time. */
    suspend fun client(agentId: String): HermesClient {
        val agent = store.find(agentId) ?: run {
            clients.remove(agentId)
            throw AgentGone()
        }
        clients[agentId]?.let { if (it.agent == agent) return it.client }
        val key = withContext(Dispatchers.IO) { openKey(Base64.getDecoder().decode(agent.sealedKey), agent.id) }
        val client = HermesClient(HermesEndpoint(agent.baseUrl.toHttpUrl(), key, agent.profile), http)
        clients[agentId] = Connected(agent, client)
        return client
    }

    /** After an agent is removed: its key leaves memory and its runs are no longer followed. */
    fun forget(agentId: String) {
        clients.remove(agentId)
        runs.value.keys.filter { it.startsWith("$agentId/") }.forEach { k ->
            jobs.remove(k)?.cancel()
            runs.update { it - k }
        }
    }

    /** Every run this process knows, finished ones until their session is reloaded. */
    val allRuns: Flow<List<LiveRun>> = runs.flatMapLatest { map ->
        if (map.isEmpty()) flowOf(emptyList())
        else combine(map.map { (k, state) -> state.map { turn -> LiveRun(k.substringBefore('/'), k.substringAfter('/'), turn) } }) { it.toList() }
    }

    /**
     * Answers an approval from a notification (decision 29), only if
     * [requestId] is still the request waiting: an old notification can
     * never answer a newer question. False when it no longer is.
     */
    suspend fun approveRequest(agentId: String, sessionId: String, requestId: String, choice: ApprovalChoice): Boolean {
        val waiting = runs.value[key(agentId, sessionId)]?.value?.takeIf { it.phase == Phase.NEEDS_YOU }?.approval ?: return false
        if (waiting.requestId != requestId || choice !in waiting.choices) return false
        return approve(agentId, sessionId, waiting, choice)
    }

    /** The live turn in a session, if any. */
    fun live(agentId: String, sessionId: String): Flow<LiveTurn?> =
        runs.flatMapLatest { map -> map[key(agentId, sessionId)] ?: flowOf(null) }

    fun activity(agentId: String): Flow<Activity> = runs.flatMapLatest { map ->
        val mine = map.filterKeys { it.startsWith("$agentId/") }.values.toList()
        if (mine.isEmpty()) flowOf(Activity.IDLE)
        else combine(mine) { turns ->
            when {
                turns.any { it.phase == Phase.NEEDS_YOU } -> Activity.NEEDS_YOU
                turns.any { it.isActive } -> Activity.WORKING
                else -> Activity.IDLE
            }
        }
    }

    /** Sessions of an agent with a run in progress, for the agent page. */
    fun liveSessions(agentId: String): Flow<Map<String, LiveTurn>> = runs.flatMapLatest { map ->
        val mine = map.filterKeys { it.startsWith("$agentId/") }
        if (mine.isEmpty()) flowOf(emptyMap())
        else combine(mine.values.toList()) { turns ->
            turns.filter { it.isActive && it.sessionId != null }.associateBy { it.sessionId!! }
        }
    }

    /**
     * Sends [text] to a session, creating the session first when
     * [sessionId] is null. Returns the session id. [onSession] gets the id
     * before the run starts, so a screen knows it before the run can finish
     * and announce itself (decision 35).
     *
     * The hub does this, not the caller: leaving the screen right after
     * pressing Send never loses the message (decision 15).
     */
    suspend fun send(
        agentId: String, sessionId: String?, text: String, newSessionModel: RunModel? = null,
        photos: List<Photo> = emptyList(),
        onSession: (String) -> Unit = {},
    ): String = scope.async { start(agentId, sessionId, text, newSessionModel, photos, onSession) }.await()

    private suspend fun start(
        agentId: String, sessionId: String?, text: String, newSessionModel: RunModel?, photos: List<Photo>, onSession: (String) -> Unit,
    ): String {
        // The message box steers a working run; a second run in the same session would hide the first.
        check(sessionId == null || runs.value[key(agentId, sessionId)]?.value?.isActive != true) { "still working" }
        val client = client(agentId)
        val sid = sessionId ?: client.createSession().id.also { created ->
            if (newSessionModel != null) setModel(agentId, created, newSessionModel)
        }
        onSession(sid)
        val model = sessionModels.get(agentId, sid)
        val state = MutableStateFlow(LiveTurn(runId = null, sessionId = sid, yourText = text, yourPhotos = photos.map { it.path }))
        runs.update { it + (key(agentId, sid) to state) }
        val idempotency = UUID.randomUUID().toString()
        val accepted = try {
            val images = if (photos.isEmpty()) emptyList() else withContext(Dispatchers.IO) { photos.map { RunImage(it.mime, it.file.readBytes()) } }
            // One retry with the same key: a lost answer returns the same run, never a second one.
            try {
                client.startRun(sid, text, idempotency, model, images)
            } catch (e: WireError.Unreachable) {
                delay(800)
                client.startRun(sid, text, idempotency, model, images)
            }
        } catch (e: Exception) {
            state.update { it.copy(phase = Phase.FAILED, error = describe(e)) }
            throw e
        }
        state.update { it.copy(runId = accepted.runId) }
        remember(ActiveRun(agentId, sid, accepted.runId, text, photos.map { it.path }))
        follow(agentId, sid, accepted.runId, state)
        return sid
    }

    /**
     * Picks the model for a session's next runs (decision 33): kept on the
     * phone for every run, and saved on the server so Hermes's own apps agree
     * (best effort: older servers lack it). null: back to the agent's default.
     */
    suspend fun setModel(agentId: String, sessionId: String, model: RunModel?, serverDefault: RunModel? = null) {
        sessionModels.set(agentId, sessionId, model)
        val saved = model ?: serverDefault ?: return
        try {
            client(agentId).setSessionModel(sessionId, saved)
        } catch (e: WireError) {
            // Older Hermes, or a model its routes can't pin: runs still carry the pick.
        }
    }

    /** Answers [request], the question you were shown. False when it is no longer the one waiting. */
    suspend fun approve(agentId: String, sessionId: String, request: ApprovalRequest, choice: ApprovalChoice): Boolean {
        val state = runs.value[key(agentId, sessionId)] ?: return false
        val runId = state.value.runId ?: return false
        if (state.value.approval != request) return false
        try {
            client(agentId).respondToApproval(runId, choice, request.requestId)
        } catch (e: WireError.Server) {
            // Answered from another app meanwhile.
            if (e.code != "approval_not_pending") throw e
        }
        // The stream confirms with approval.responded; clear now so the sheet closes at once.
        state.update { it.answered(request) }
        return true
    }

    suspend fun stop(agentId: String, sessionId: String) {
        val state = runs.value[key(agentId, sessionId)] ?: return
        val runId = state.value.runId ?: return
        state.update { it.copy(phase = Phase.STOPPING) }
        try {
            client(agentId).stop(runId)
        } catch (e: Exception) {
            if (e is WireError.Server && e.code == "run_not_active") return
            // Not stopped: say where it really stands, so you can press Stop again.
            state.update { t ->
                if (t.phase != Phase.STOPPING) t else t.copy(phase = if (t.approval != null) Phase.NEEDS_YOU else Phase.WORKING)
            }
            throw e
        }
    }

    suspend fun steer(agentId: String, sessionId: String, text: String) {
        val runId = runs.value[key(agentId, sessionId)]?.value?.runId ?: return
        client(agentId).steer(runId, text)
    }

    /** Called by the session screen once it has reloaded the transcript. */
    fun clearFinished(agentId: String, sessionId: String) {
        val k = key(agentId, sessionId)
        if (runs.value[k]?.value?.isActive == false) runs.update { it - k }
    }

    /** After a restart: reattach to every run that was going when the process died. */
    fun restore() {
        scope.launch {
            store.load()
            for (run in activeMutex.withLock { activeFile.read().orEmpty() }) {
                if (store.find(run.agentId) == null) { forgetActive(run.runId); continue }
                val state = MutableStateFlow(LiveTurn(run.runId, run.sessionId, run.yourText, yourPhotos = run.photos.filter { File(it).isFile }, phase = Phase.RECONNECTING))
                runs.update { it + (key(run.agentId, run.sessionId) to state) }
                follow(run.agentId, run.sessionId, run.runId, state)
            }
        }
    }

    private fun follow(agentId: String, sessionId: String, runId: String, state: MutableStateFlow<LiveTurn>) {
        val k = key(agentId, sessionId)
        jobs.remove(k)?.cancel()
        // Undispatched, so the job is on record before anything else can happen to it.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val self = coroutineContext.job
            jobs[k] = self
            var backoff = 1_000L
            suspend fun waitToRetry() {
                withTimeoutOrNull(backoff) { networkAvailable.first() }
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
            while (state.value.isActive) {
                try {
                    val connected = { state.update { if (it.phase == Phase.RECONNECTING) it.copy(phase = Phase.WORKING) else it } }
                    client(agentId).runEvents(runId, state.value.lastSeq, onOpen = connected).collect { e ->
                        state.update { LiveTurnReducer.reduce(it, e) }
                        backoff = 1_000L
                    }
                    // The stream closed. Either the run ended (its terminal event was
                    // the last one) or the server dropped us: ask.
                    if (state.value.isActive) {
                        val status = client(agentId).runStatus(runId)
                        if (status.isTerminal) {
                            state.update { settle(it, status) }
                        } else {
                            // Closed early but still running (a slow-reader cutoff): wait, then resume.
                            waitToRetry()
                        }
                    }
                } catch (e: WireError.NotFound) {
                    // Hermes restarted and forgot the run; the transcript has what was saved.
                    state.update { LiveTurnReducer.reduce(it, RunEvent.Completed(null, null)).copy(truncated = true) }
                } catch (e: WireError.Unauthorized) {
                    state.update { it.copy(phase = Phase.FAILED, error = describe(e)) }
                } catch (e: WireError) {
                    state.update { it.reconnecting() }
                    waitToRetry()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is SecretUnavailable && e.temporary) {
                        // The key opens only while the phone is unlocked (decision 8); the run itself goes on.
                        state.update { it.reconnecting() }
                        waitToRetry()
                    } else {
                        state.update { it.copy(phase = Phase.FAILED, error = describe(e)) }
                    }
                }
            }
            jobs.remove(k, self)
            forgetActive(runId)
            finished.tryEmit(RunFinished(agentId, sessionId))
        }
    }

    /** The end of a run whose last event never arrived, from what Hermes says about it. */
    private fun settle(turn: LiveTurn, status: RunStatus): LiveTurn = LiveTurnReducer.reduce(
        turn,
        when (status.status) {
            "completed" -> RunEvent.Completed(null, status.output)
            "failed" -> RunEvent.Failed(null, status.error)
            else -> RunEvent.Cancelled(null)
        },
    )

    // -- the active-run file ---------------------------------------------------------------

    @Serializable
    private data class ActiveRun(val agentId: String, val sessionId: String, val runId: String, val yourText: String, val photos: List<String> = emptyList())

    private suspend fun remember(run: ActiveRun) = editActive { it.filterNot { r -> r.runId == run.runId } + run }

    private suspend fun forgetActive(runId: String) = editActive { list -> list.filterNot { it.runId == runId } }

    /** Best effort: a run missing here is only not picked up again after the app ends. */
    private suspend fun editActive(change: (List<ActiveRun>) -> List<ActiveRun>) = activeMutex.withLock {
        try {
            activeFile.write(change(activeFile.read().orEmpty()))
        } catch (e: IOException) {
            // The disk is full; the run itself is unaffected.
        }
    }

    private fun key(agentId: String, sessionId: String) = "$agentId/$sessionId"
}

private class AgentGone : IllegalStateException("agent removed")

/** A short, human reason for a failure. Never includes the key or the full URL. */
fun describe(e: Throwable): String = when (e) {
    is WireError.Unauthorized -> "The agent refused the key."
    is WireError.Unreachable -> "Can't reach the agent."
    is WireError.CleartextRefused -> "Refused to send the key over plain http to a public address."
    is WireError.Redirected -> "The server tried to redirect; SlopBuddy doesn't follow redirects with a key."
    is WireError.NotFound -> "The agent doesn't know this anymore."
    is WireError.Server -> e.message ?: "The agent ran into a problem."
    is WireError.Protocol -> "The answer didn't look like Hermes."
    is SecretUnavailable -> "This phone can't open the saved key. Unlock the phone, or connect the agent again."
    is AgentGone -> "This agent was removed."
    else -> "Something went wrong."
}
