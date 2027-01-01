// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.odysseus

import com.xblackbytesx.slopbuddy.protocol.SseEvent
import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalRequest
import com.xblackbytesx.slopbuddy.protocol.agent.RunEvent
import kotlinx.serialization.json.JsonObject

/**
 * Turns one run's stream into [RunEvent]s. Odysseus numbers nothing, but
 * replays a run exactly and from its start, so an event's place in the
 * stream is its `seq`. One reader per connection, fed every event.
 */
internal class OdysseusEvents(private val canAnswer: Boolean) {
    private var place = 0L
    private var error: String? = null
    private var asksFirst = false
    private var options: String? = null

    fun read(sse: SseEvent): List<RunEvent> {
        val seq = place++
        if (sse.data.trim() == "[DONE]") return ending(seq)
        val e = runCatching { Wire.json.parseToJsonElement(sse.data) as? JsonObject }.getOrNull() ?: return emptyList()
        if (sse.event == "error" || (e.int("status") ?: 0) >= 400 || (e.str("type") == null && e.str("error") != null)) {
            // Odysseus may still recover and answer, so this counts only at the end.
            error = e.str("error") ?: e.str("text") ?: "The agent ran into a problem."
            return emptyList()
        }
        val delta = e.str("delta")
        return when (e.str("type")) {
            "final_response" -> listOf(answer(RunEvent.FinalText(seq, e.str("content") ?: delta.orEmpty())))
            "tool_start" -> listOf(RunEvent.ToolStarted(seq, e.str("tool") ?: "tool", e.str("command"), e.callId))
            "tool_output" -> listOfNotNull(toolOutput(seq, e))
            "ask_user" -> listOfNotNull(e.obj("data")?.let { question(seq, it) })
            "agent_terminal" -> {
                e.obj("data")?.obj("failure")?.str("message")?.let { error = it }
                emptyList()
            }
            else -> when {
                delta.isNullOrEmpty() -> emptyList()
                e.bool("thinking") == true -> listOf(RunEvent.Reasoning(seq, delta))
                delta == THINKING_END -> listOf(RunEvent.TextWasThinking(seq))
                // A new answer after one that was already final takes its place.
                e.str("replacement_scope") == "turn" -> listOf(answer(RunEvent.FinalText(seq, delta)))
                else -> listOf(answer(RunEvent.Delta(seq, delta)))
            }
        }
    }

    private fun answer(event: RunEvent): RunEvent {
        error = null
        return event
    }

    private fun ending(seq: Long): List<RunEvent> = when {
        asksFirst -> emptyList() // Not over: it goes on once you answer.
        error != null -> listOf(RunEvent.Failed(seq, error))
        // The choices go last: a final text, which comes after them, would wipe them.
        else -> listOfNotNull(options?.let { RunEvent.Interim(seq, it, alreadyStreamed = false) }, RunEvent.Completed(seq, null))
    }

    private fun toolOutput(seq: Long, e: JsonObject): RunEvent? {
        // Waits for your OK, or for the step that does: it has not run.
        if (e.bool("approval_required") == true || e.bool("deferred") == true) return null
        val failed = !e.str("error").isNullOrBlank() || e.bool("blocked") == true || e.bool("operation_succeeded") == false ||
            (e.int("exit_code") ?: 0) != 0
        return RunEvent.ToolCompleted(seq, e.str("tool") ?: "tool", null, failed, e.str("output"), e.callId)
    }

    private fun question(seq: Long, card: JsonObject): RunEvent? {
        if (!card.isApproval) {
            options = optionsText(card)
            return null
        }
        asksFirst = true
        return RunEvent.ApprovalRequested(seq, approvalRequest(card, canAnswer))
    }

    private val JsonObject.callId: String? get() = str("call_id") ?: str("tool_call_id")

    private companion object {
        const val THINKING_END = "</think>"
    }
}

/**
 * The card as SlopBuddy asks it. The trap: `approve` means the whole chat,
 * and `approve_task` the whole task, unless Odysseus itself calls it
 * "Allow once". A wider yes must never be shown as a smaller one.
 */
internal fun approvalRequest(card: JsonObject, canAnswer: Boolean): ApprovalRequest {
    val action = card.obj("action")
    val tool = action?.str("tool")
    val content = action?.str("content")?.takeIf { it.isNotBlank() }
    return ApprovalRequest(
        requestId = card.str("approval_id"),
        command = if (tool == null || tool == "bash") content ?: tool else listOfNotNull(tool, content).joinToString("\n"),
        description = card.str("description")?.takeIf { it.isNotBlank() } ?: card.str("question"),
        choices = if (!canAnswer) emptyList() else card.objects("options").mapNotNull { option ->
            when (option.str("value")) {
                "approve_task" -> if (option.str("label").equals("Allow once", ignoreCase = true)) ApprovalChoice.ONCE else ApprovalChoice.TASK
                "approve" -> ApprovalChoice.SESSION
                "deny" -> ApprovalChoice.DENY
                else -> null
            }
        }.distinct(),
        answerIn = if (canAnswer) null else "Odysseus",
    )
}

/** What the agent offers to pick from; you answer in your own words. The question itself is in its text. */
internal fun optionsText(card: JsonObject): String? = card.objects("options").mapNotNull { option ->
    val label = option.str("label")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    "- " + listOfNotNull(label, option.str("description")?.takeIf { it.isNotBlank() }).joinToString(": ")
}.joinToString("\n").ifEmpty { null }
