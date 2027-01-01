// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.agent

import kotlinx.coroutines.flow.Flow

/**
 * What SlopBuddy needs from an agent, whichever kind it is (decision 43).
 * Sessions live on the agent's server; work is a run that goes on when the
 * phone drops the connection. Each kind maps its own wire format to these
 * types and its own errors to `WireError`, so the hub and the screens never
 * know which one they talk to.
 */
interface AgentClient {
    suspend fun sessions(limit: Int = 50, offset: Int = 0): AgentSessionPage
    suspend fun session(id: String): AgentSession
    suspend fun createSession(): AgentSession

    /** Changes what is not null. */
    suspend fun updateSession(id: String, title: String? = null, pinned: Boolean? = null, archived: Boolean? = null): AgentSession
    suspend fun deleteSession(id: String)

    /** The newest messages of a session, oldest first. */
    suspend fun messages(sessionId: String): List<AgentMessage>

    /**
     * Starts one turn and returns the run's id. Asking again with the same
     * [idempotencyKey] returns the same run, never a second one.
     */
    suspend fun startRun(sessionId: String, text: String, idempotencyKey: String, model: RunModel?, images: List<RunImage>): String

    /**
     * The run's events after [afterSeq] (null: from the start). Ends when the
     * server closes the stream and throws a `WireError` when the connection
     * drops. [onOpen] runs once connected: a run may stay quiet for minutes.
     */
    fun runEvents(run: RunRef, afterSeq: Long?, onOpen: () -> Unit = {}): Flow<RunEvent>

    /** How a run ended, as its last event would have said it; null while it still goes. */
    suspend fun outcome(run: RunRef): RunEvent?

    /** Answers [request]. One already answered elsewhere is not an error. */
    suspend fun answer(run: RunRef, request: ApprovalRequest, choice: ApprovalChoice)

    /** Stops a run. One that is already over is not an error. */
    suspend fun stop(run: RunRef)

    /** Adds a message to a run that is still working. */
    suspend fun steer(run: RunRef, text: String)

    suspend fun modelOptions(): ModelOptions

    /** Saves [model] on the session on the server, for the agent's other apps. */
    suspend fun saveModel(sessionId: String, model: RunModel)

    /** Scheduled jobs, paused ones included (decision 34); null when this agent has no scheduler. */
    suspend fun jobs(): List<AgentJob>?
    suspend fun pauseJob(id: String): AgentJob
    suspend fun resumeJob(id: String): AgentJob
    suspend fun runJob(id: String): AgentJob
    suspend fun deleteJob(id: String)
}

data class AgentSession(
    val id: String,
    val title: String? = null,
    val preview: String? = null,
    /** Seconds since 1970. */
    val lastActive: Double? = null,
    /** Where it was started, when that was another app. */
    val via: String? = null,
    val pinned: Boolean = false,
    /** Archived, or the agent's own working session: not listed. */
    val hidden: Boolean = false,
)

data class AgentSessionPage(val sessions: List<AgentSession> = emptyList(), val hasMore: Boolean = false)

/** One saved message. [id] is null when the server gives none. */
data class AgentMessage(
    val id: String?,
    val role: Role,
    val text: String,
    /** Photos sent with it; the server keeps them. */
    val photos: Int = 0,
    val thinking: String? = null,
    val toolCalls: List<ToolCall> = emptyList(),
    /** For [Role.TOOL]: which tool answered, and which call it answers. */
    val toolName: String? = null,
    val toolCallId: String? = null,
) {
    /** OTHER (system prompts, unknown roles) is never shown. */
    enum class Role { USER, AGENT, TOOL, OTHER }

    data class ToolCall(val id: String?, val name: String)
}

/** The models an agent can use, per provider. [model] and [provider] are its default. */
data class ModelOptions(
    val providers: List<ProviderModels> = emptyList(),
    val model: String? = null,
    val provider: String? = null,
)

data class ProviderModels(
    val slug: String,
    val name: String? = null,
    val isCurrent: Boolean = false,
    /** Declared in the agent's own config, not a catalog. */
    val isUserDefined: Boolean = false,
    val models: List<String> = emptyList(),
)

/** A scheduled job (decision 34). Times are ISO-8601, with or without an offset. */
data class AgentJob(
    val id: String,
    val name: String? = null,
    val prompt: String? = null,
    /** A five-field cron pattern, or the agent's own words. */
    val schedule: String? = null,
    val state: State = State.SCHEDULED,
    /** Apart from [state]: a paused job can still be running. */
    val isPaused: Boolean = false,
    val nextRunAt: String? = null,
    val lastRunAt: String? = null,
    val lastError: String? = null,
    /** Where results go: "local" (kept on the agent's server), "origin", or a platform target. */
    val deliverTargets: List<String> = emptyList(),
    val runsDone: Int = 0,
    /** null: no limit. */
    val runsTotal: Int? = null,
) {
    enum class State { RUNNING, SCHEDULED, PAUSED, FAILED, DONE }

    val isRunning: Boolean get() = state == State.RUNNING
}
