// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.agents

import androidx.compose.runtime.Immutable
import com.xblackbytesx.slopbuddy.protocol.hermes.ApprovalRequest
import com.xblackbytesx.slopbuddy.protocol.hermes.HermesMessage
import com.xblackbytesx.slopbuddy.protocol.hermes.RunEvent

/**
 * What an agent session looks like on screen (decision 14): your turns, and
 * the agent's turns made of prose, quiet groups of steps (tool calls) and
 * folded thinking. The same parts come from the saved transcript and from a
 * live run, so a finished run swaps in without the screen changing shape.
 */
@Immutable
sealed interface TurnPart {
    val key: String

    data class Prose(override val key: String, val text: String) : TurnPart
    data class Thinking(override val key: String, val text: String) : TurnPart
    data class Steps(override val key: String, val steps: List<Step>) : TurnPart
}

@Immutable
data class Step(
    val key: String,
    val tool: String,
    /** What the tool was asked (the command, the query), when known. */
    val detail: String?,
    /** A short look at the result. */
    val result: String?,
    val state: State,
    val seconds: Double? = null,
) {
    enum class State { RUNNING, DONE, FAILED }
}

@Immutable
sealed interface TranscriptItem {
    val key: String

    /** [photos]: how many photos went with it (decision 37); Hermes keeps them, we show a chip. */
    data class You(override val key: String, val text: String, val photos: Int = 0) : TranscriptItem
    data class Agent(override val key: String, val parts: List<TurnPart>) : TranscriptItem
}

object Transcript {
    /** Saved messages (oldest first) to screen items. */
    fun build(messages: List<HermesMessage>): List<TranscriptItem> {
        val items = mutableListOf<TranscriptItem>()
        var parts: MutableList<TurnPart>? = null
        var turnKey = ""

        fun flush() {
            parts?.takeIf { it.isNotEmpty() }?.let { items += TranscriptItem.Agent(turnKey, it.toList()) }
            parts = null
        }

        fun agentParts(mid: String): MutableList<TurnPart> =
            parts ?: mutableListOf<TurnPart>().also { parts = it; turnKey = "a:$mid" }

        messages.forEachIndexed { index, m ->
            // Hermes numbers its messages; the place in the list stands in where it doesn't, so keys never collide.
            val mid = m.savedId ?: "#$index"
            when (m.role) {
                "user" -> {
                    flush()
                    val photos = m.photoCount
                    val text = if (photos > 0) m.photoText else m.text
                    if (text.isNotBlank() || photos > 0) items += TranscriptItem.You("u:$mid", text, photos)
                }
                "assistant" -> {
                    val p = agentParts(mid)
                    val thinking = (m.reasoning ?: m.reasoningContent)?.takeIf { it.isNotBlank() }
                    if (thinking != null) p += TurnPart.Thinking("t:$mid", thinking)
                    if (m.text.isNotBlank()) p += TurnPart.Prose("p:$mid", m.text)
                    val calls = m.requestedToolCalls
                    if (calls.isNotEmpty()) {
                        val newSteps = calls.mapIndexed { i, (id, name) ->
                            Step(key = id ?: "s:$mid:$i", tool = name, detail = null, result = null, state = Step.State.DONE)
                        }
                        p.appendSteps("g:$mid", newSteps)
                    }
                }
                "tool" -> {
                    val p = agentParts(mid)
                    val result = m.text.take(RESULT_PREVIEW).ifBlank { null }
                    val group = p.lastOrNull() as? TurnPart.Steps
                    val index = group?.steps?.indexOfFirst { it.key == m.toolCallId } ?: -1
                    if (group != null && index >= 0) {
                        val updated = group.steps.toMutableList().also { it[index] = it[index].copy(result = result) }
                        p[p.lastIndex] = group.copy(steps = updated)
                    } else {
                        p.appendSteps("g:$mid", listOf(Step("s:$mid", m.toolName ?: "tool", null, result, Step.State.DONE)))
                    }
                }
                else -> Unit // system prompts and unknown roles are not shown.
            }
        }
        flush()
        return items
    }

    private fun MutableList<TurnPart>.appendSteps(key: String, steps: List<Step>) {
        val last = lastOrNull()
        if (last is TurnPart.Steps) this[lastIndex] = last.copy(steps = last.steps + steps) else add(TurnPart.Steps(key, steps))
    }

    const val RESULT_PREVIEW = 400
}

/** Where a live run stands, as the person should understand it. */
enum class Phase {
    STARTING, WORKING, NEEDS_YOU, STOPPING, RECONNECTING, DONE, FAILED, STOPPED;

    val isActive: Boolean get() = this != DONE && this != FAILED && this != STOPPED
}

@Immutable
data class LiveTurn(
    val runId: String?,
    val sessionId: String?,
    val yourText: String,
    val parts: List<TurnPart> = emptyList(),
    /** Paths of the photos you sent (decision 37), shown as thumbnails while the turn is live. */
    val yourPhotos: List<String> = emptyList(),
    val approval: ApprovalRequest? = null,
    val phase: Phase = Phase.STARTING,
    val error: String? = null,
    val lastSeq: Long? = null,
    /** Hermes dropped early events; the saved transcript is the only full record. */
    val truncated: Boolean = false,
) {
    val isActive: Boolean get() = phase.isActive

    /** The connection dropped; a question still waiting, or your Stop, stays on screen meanwhile. */
    fun reconnecting(): LiveTurn = when {
        phase == Phase.STOPPING -> this
        approval != null -> copy(phase = Phase.NEEDS_YOU)
        else -> copy(phase = Phase.RECONNECTING)
    }

    /** [request] was answered, here or elsewhere. A newer question, or your Stop, is left alone. */
    fun answered(request: ApprovalRequest): LiveTurn =
        if (approval != request) this
        else copy(approval = null, phase = if (phase == Phase.NEEDS_YOU) Phase.WORKING else phase)
}

/** Folds run events into a [LiveTurn]. Pure; every case is unit-tested. */
object LiveTurnReducer {
    fun reduce(turn: LiveTurn, event: RunEvent): LiveTurn {
        val t = if (event.seq != null) turn.copy(lastSeq = event.seq) else turn
        val key = "live:${event.seq ?: t.parts.size}"
        return when (event) {
            is RunEvent.Delta -> t.copy(parts = t.parts.appendProse(key, event.text), phase = t.working())
            is RunEvent.Interim ->
                if (event.alreadyStreamed || event.text.isBlank()) t
                else t.copy(parts = t.parts.appendProse(key, event.text, newParagraph = true), phase = t.working())
            is RunEvent.Reasoning -> {
                val last = t.parts.lastOrNull()
                val parts = if (last is TurnPart.Thinking) t.parts.dropLast(1) + last.copy(text = last.text + event.text)
                else t.parts + TurnPart.Thinking(key, event.text)
                t.copy(parts = parts, phase = t.working())
            }
            is RunEvent.ToolStarted -> {
                val step = Step(event.callId ?: key, event.tool, event.preview?.takeIf { it.isNotBlank() }, null, Step.State.RUNNING)
                val last = t.parts.lastOrNull()
                val parts = if (last is TurnPart.Steps) t.parts.dropLast(1) + last.copy(steps = last.steps + step)
                else t.parts + TurnPart.Steps("g:$key", listOf(step))
                t.copy(parts = parts, phase = t.working())
            }
            is RunEvent.ToolCompleted -> t.copy(parts = t.parts.completeStep(event), phase = t.working())
            is RunEvent.ApprovalRequested -> t.copy(approval = event.request, phase = Phase.NEEDS_YOU)
            is RunEvent.ApprovalResolved ->
                if (t.approval == null || event.requestId == null || event.requestId == t.approval.requestId) {
                    t.copy(approval = null, phase = if (t.phase == Phase.STOPPING) Phase.STOPPING else Phase.WORKING)
                } else {
                    t
                }
            is RunEvent.Status -> when (event.name) {
                "run.stopping" -> t.copy(phase = Phase.STOPPING)
                else -> t.copy(phase = t.working())
            }
            is RunEvent.Completed -> {
                val hasProse = t.parts.any { it is TurnPart.Prose && it.text.isNotBlank() }
                val parts = if (!hasProse && !event.output.isNullOrBlank()) t.parts + TurnPart.Prose(key, event.output!!) else t.parts
                t.copy(parts = parts.finishRunning(Step.State.DONE), approval = null, phase = Phase.DONE)
            }
            is RunEvent.Failed -> t.copy(parts = t.parts.finishRunning(Step.State.FAILED), approval = null, phase = Phase.FAILED, error = event.error)
            is RunEvent.Cancelled -> t.copy(parts = t.parts.finishRunning(Step.State.FAILED), approval = null, phase = Phase.STOPPED)
            is RunEvent.ReplayTruncated -> t.copy(truncated = true)
            is RunEvent.Unknown -> t
        }
    }

    private fun LiveTurn.working(): Phase = when (phase) {
        Phase.NEEDS_YOU -> if (approval != null) Phase.NEEDS_YOU else Phase.WORKING
        Phase.STOPPING -> Phase.STOPPING
        else -> Phase.WORKING
    }

    private fun List<TurnPart>.appendProse(key: String, text: String, newParagraph: Boolean = false): List<TurnPart> {
        val last = lastOrNull()
        return if (last is TurnPart.Prose) {
            val joined = if (newParagraph && last.text.isNotBlank()) last.text.trimEnd() + "\n\n" + text else last.text + text
            dropLast(1) + last.copy(text = joined)
        } else {
            this + TurnPart.Prose(key, text)
        }
    }

    private fun List<TurnPart>.completeStep(e: RunEvent.ToolCompleted): List<TurnPart> {
        val result = e.preview?.take(Transcript.RESULT_PREVIEW)?.ifBlank { null }
        val state = if (e.failed) Step.State.FAILED else Step.State.DONE
        for (i in indices.reversed()) {
            val group = this[i] as? TurnPart.Steps ?: continue
            val idx = group.steps.indexOfLast { s ->
                if (e.callId != null) s.key == e.callId else s.tool == e.tool && s.state == Step.State.RUNNING
            }
            if (idx >= 0) {
                val steps = group.steps.toMutableList()
                steps[idx] = steps[idx].copy(state = state, result = result ?: steps[idx].result, seconds = e.durationSeconds)
                return toMutableList().also { it[i] = group.copy(steps = steps) }
            }
        }
        return this
    }

    private fun List<TurnPart>.finishRunning(state: Step.State): List<TurnPart> = map { part ->
        if (part is TurnPart.Steps && part.steps.any { it.state == Step.State.RUNNING }) {
            part.copy(steps = part.steps.map { if (it.state == Step.State.RUNNING) it.copy(state = state) else it })
        } else {
            part
        }
    }
}
