// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.hermes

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
import com.xblackbytesx.slopbuddy.protocol.agent.ProviderModels
import com.xblackbytesx.slopbuddy.protocol.agent.RunEvent
import com.xblackbytesx.slopbuddy.protocol.agent.RunImage
import com.xblackbytesx.slopbuddy.protocol.agent.RunModel
import com.xblackbytesx.slopbuddy.protocol.agent.RunRef
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

/** Hermes as an [AgentClient] (decision 43); [client] speaks its wire format. */
class HermesAgent(private val client: HermesClient) : AgentClient {
    override val abilities get() = ABILITIES

    override suspend fun sessions(limit: Int, offset: Int): AgentSessionPage {
        val page = client.sessions(limit, offset)
        return AgentSessionPage(page.data.map { it.toAgent() }, page.hasMore)
    }

    override suspend fun session(id: String): AgentSession = client.session(id).toAgent()
    override suspend fun createSession(model: RunModel?): AgentSession = client.createSession().toAgent()
    override suspend fun updateSession(id: String, title: String?, pinned: Boolean?, archived: Boolean?): AgentSession =
        client.updateSession(id, title, pinned, archived).toAgent()
    override suspend fun deleteSession(id: String) = client.deleteSession(id)

    override suspend fun messages(sessionId: String): List<AgentMessage> = client.messages(sessionId).data.map { it.toAgent() }

    /** One retry with the same key: after a lost answer Hermes returns the same run, never a second one. */
    override suspend fun startRun(sessionId: String, text: String, model: RunModel?, images: List<RunImage>): String {
        val key = UUID.randomUUID().toString()
        return try {
            client.startRun(sessionId, text, key, model, images)
        } catch (e: WireError.Unreachable) {
            delay(800)
            client.startRun(sessionId, text, key, model, images)
        }.runId
    }

    override fun runEvents(run: RunRef, afterSeq: Long?, onOpen: () -> Unit): Flow<RunEvent> = client.runEvents(run.runId, afterSeq, onOpen)

    override suspend fun outcome(run: RunRef): RunEvent? = client.runStatus(run.runId).let { status ->
        when {
            !status.isTerminal -> null
            status.status == "completed" -> RunEvent.Completed(null, status.output)
            status.status == "failed" -> RunEvent.Failed(null, status.error)
            else -> RunEvent.Cancelled(null)
        }
    }

    override suspend fun answer(run: RunRef, request: ApprovalRequest, choice: ApprovalChoice): RunEvent? {
        unlessOver("approval_not_pending") { client.respondToApproval(run.runId, choice, request.requestId) }
        return null // The same run goes on.
    }

    override suspend fun stop(run: RunRef) = unlessOver("run_not_active") { client.stop(run.runId) }

    override suspend fun steer(run: RunRef, text: String) = client.steer(run.runId, text)

    override suspend fun modelOptions(): ModelOptions = client.modelOptions().let { options ->
        ModelOptions(
            providers = options.providers.map { ProviderModels(it.slug, it.name, it.isCurrent, it.isUserDefined, it.models) },
            model = options.model,
            provider = options.provider,
        )
    }

    override suspend fun saveModel(sessionId: String, model: RunModel) = client.setSessionModel(sessionId, model)

    override suspend fun jobs(): List<AgentJob>? = try {
        client.jobs().map { it.toAgent() }
    } catch (e: WireError.NotFound) {
        null // An older Hermes, without the jobs API.
    } catch (e: WireError.Server) {
        if (e.status != 501) throw e
        null // The cron module is missing.
    }

    override suspend fun pauseJob(id: String): AgentJob = client.pauseJob(id).toAgent()
    override suspend fun resumeJob(id: String): AgentJob = client.resumeJob(id).toAgent()
    override suspend fun runJob(id: String): AgentJob = client.runJob(id).toAgent()
    override suspend fun deleteJob(id: String) = client.deleteJob(id)

    /** [code] is Hermes saying what was asked has already happened. */
    private suspend fun unlessOver(code: String, call: suspend () -> Unit) {
        try {
            call()
        } catch (e: WireError.Server) {
            if (e.code != code) throw e
        }
    }

    companion object {
        val ABILITIES = AgentAbilities(steer = true, limited = false)
    }
}

/** The names Hermes uses for the answers to an approval. */
internal val ApprovalChoice.wire: String
    get() = when (this) {
        ApprovalChoice.ONCE -> "once"
        ApprovalChoice.TASK -> error("Hermes never offers this")
        ApprovalChoice.SESSION -> "session"
        ApprovalChoice.ALWAYS -> "always"
        ApprovalChoice.DENY -> "deny"
    }

internal fun approvalChoiceOf(wire: String): ApprovalChoice? = (ApprovalChoice.entries - ApprovalChoice.TASK).firstOrNull { it.wire == wire }

fun HermesSession.toAgent() = AgentSession(
    id = id,
    title = title,
    preview = preview,
    lastActive = lastActive ?: startedAt,
    via = source?.takeIf { it != "api_server" && it.isNotBlank() },
    pinned = pinned,
    hidden = isInternalChild || archived,
)

fun HermesMessage.toAgent() = AgentMessage(
    id = savedId,
    role = when (role) {
        "user" -> AgentMessage.Role.USER
        "assistant" -> AgentMessage.Role.AGENT
        "tool" -> AgentMessage.Role.TOOL
        else -> AgentMessage.Role.OTHER
    },
    // Hermes's photo notes hold server paths; they are only on your own messages.
    text = if (role == "user" && photoCount > 0) photoText else text,
    photos = if (role == "user") photoCount else 0,
    thinking = reasoning ?: reasoningContent,
    toolCalls = requestedToolCalls.map { (callId, name) -> AgentMessage.ToolCall(callId, name) },
    toolName = toolName,
    toolCallId = toolCallId,
)

fun HermesJob.toAgent() = AgentJob(
    id = id,
    name = name,
    prompt = prompt,
    schedule = scheduleDisplay,
    state = when {
        isRunning -> AgentJob.State.RUNNING
        state == "error" -> AgentJob.State.FAILED
        state == "completed" -> AgentJob.State.DONE
        isPaused -> AgentJob.State.PAUSED
        lastStatus == "error" -> AgentJob.State.FAILED
        else -> AgentJob.State.SCHEDULED
    },
    isPaused = isPaused,
    nextRunAt = nextRunAt,
    lastRunAt = lastRunAt,
    lastError = lastError,
    deliverTargets = deliverTargets,
    runsDone = repeat?.completed ?: 0,
    runsTotal = repeat?.times,
)
