// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.agent

import kotlinx.serialization.Serializable

/** One event of a run. [seq] is its replay position; null for what was found out another way. */
sealed interface RunEvent {
    val seq: Long?

    data class Delta(override val seq: Long?, val text: String) : RunEvent
    /** Commentary between tool calls; [alreadyStreamed] means the deltas already carried it. */
    data class Interim(override val seq: Long?, val text: String, val alreadyStreamed: Boolean) : RunEvent
    data class Reasoning(override val seq: Long?, val text: String) : RunEvent
    /** The text since the last step turned out to be thinking. */
    data class TextWasThinking(override val seq: Long?) : RunEvent
    /** Replaces everything this run has said so far; its steps stay. */
    data class FinalText(override val seq: Long?, val text: String) : RunEvent
    data class ToolStarted(override val seq: Long?, val tool: String, val preview: String?, val callId: String?) : RunEvent
    data class ToolCompleted(
        override val seq: Long?,
        val tool: String,
        val durationSeconds: Double?,
        val failed: Boolean,
        val preview: String?,
        val callId: String?,
    ) : RunEvent
    data class ApprovalRequested(override val seq: Long?, val request: ApprovalRequest) : RunEvent
    data class ApprovalResolved(override val seq: Long?, val requestId: String?) : RunEvent
    /** The run moved on without anything to show; [stopping] once a stop is under way. */
    data class Status(override val seq: Long?, val stopping: Boolean) : RunEvent
    data class Completed(override val seq: Long?, val output: String?) : RunEvent
    data class Failed(override val seq: Long?, val error: String?) : RunEvent
    data class Cancelled(override val seq: Long?) : RunEvent
    /** The same work goes on in another run: what follows an approval, for some agents. */
    data class ContinuedIn(override val seq: Long?, val runId: String) : RunEvent
    /** The server dropped old events; the transcript must be reloaded afterwards. */
    data class ReplayTruncated(override val seq: Long?) : RunEvent
    data class Unknown(override val seq: Long?, val name: String) : RunEvent
}

/** An approval prompt. [command] is what the agent wants to do, as its server shows it. */
data class ApprovalRequest(
    val requestId: String?,
    val command: String?,
    val description: String?,
    /** The answers this request takes; empty when it can't be answered here. */
    val choices: List<ApprovalChoice>,
    /** Where to answer it instead, when [choices] is empty. */
    val answerIn: String? = null,
)

/** TASK: this action and everything else the agent needs to finish the same task. */
enum class ApprovalChoice { ONCE, TASK, SESSION, ALWAYS, DENY }

/** A run, named the way every agent can find it again. */
data class RunRef(val sessionId: String, val runId: String)

/** A model for one session's runs (decision 33). Saved on the phone and in backups: keep the names. */
@Serializable
data class RunModel(val model: String, val provider: String? = null)

/**
 * A photo sent with a run (decision 37): already shrunk and stripped of
 * metadata by the app, as one of the types agents accept.
 */
class RunImage(val mime: String, val bytes: ByteArray) {
    init { require(mime in TYPES) { "photos are PNG, JPEG, GIF or WebP" } }

    /** As an `image_url` part carries it; also used for OpenAI-compatible chats (decision 38). */
    fun dataUrl(): String = "data:$mime;base64," + java.util.Base64.getEncoder().encodeToString(bytes)

    override fun toString() = "RunImage($mime, ${bytes.size} bytes)"

    companion object {
        val TYPES = setOf("image/png", "image/jpeg", "image/gif", "image/webp")
        /** Hermes refuses more in one message; one limit for every agent and chat. */
        const val MAX_PER_MESSAGE = 10
    }
}
