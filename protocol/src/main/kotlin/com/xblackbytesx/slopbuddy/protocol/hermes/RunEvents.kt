// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.hermes

import com.xblackbytesx.slopbuddy.protocol.SseEvent
import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalRequest
import com.xblackbytesx.slopbuddy.protocol.agent.RunEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Maps one SSE frame from /v1/runs/{id}/events to a [RunEvent]; null for frames that are not JSON objects. */
object RunEvents {
    fun parse(frame: SseEvent): RunEvent? {
        val obj = runCatching { Wire.json.parseToJsonElement(frame.data) }.getOrNull() as? JsonObject ?: return null
        val seq = obj.long("seq") ?: frame.id?.toLongOrNull()
        val name = obj.str("event") ?: frame.event ?: return null
        return when (name) {
            "message.delta" -> RunEvent.Delta(seq, obj.str("delta").orEmpty())
            "message.interim" -> RunEvent.Interim(seq, obj.str("text").orEmpty(), obj.bool("already_streamed") == true)
            "reasoning.available" -> RunEvent.Reasoning(seq, obj.str("text").orEmpty())
            "tool.started" -> RunEvent.ToolStarted(seq, obj.str("tool") ?: obj.str("tool_name") ?: "tool", obj.str("preview"), obj.str("tool_call_id"))
            "tool.completed", "tool.failed" -> RunEvent.ToolCompleted(
                seq,
                tool = obj.str("tool") ?: obj.str("tool_name") ?: "tool",
                durationSeconds = obj.num("duration"),
                failed = name == "tool.failed" || obj.bool("error") == true,
                preview = obj.str("preview"),
                callId = obj.str("tool_call_id"),
            )
            "approval.request" -> RunEvent.ApprovalRequested(seq, approvalOf(obj))
            "approval.responded" -> RunEvent.ApprovalResolved(seq, obj.str("request_id"))
            "run.completed" -> RunEvent.Completed(seq, obj.str("output"))
            "run.failed" -> RunEvent.Failed(seq, obj.str("error"))
            "run.cancelled", "run.interrupted" -> RunEvent.Cancelled(seq)
            "run.queued", "run.started", "run.steered", "run.stopping" -> RunEvent.Status(seq, stopping = name == "run.stopping")
            "replay.truncated" -> RunEvent.ReplayTruncated(seq)
            else -> RunEvent.Unknown(seq, name)
        }
    }

    fun approvalOf(obj: JsonObject): ApprovalRequest {
        val choices = (obj["choices"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(::approvalChoiceOf) }
            // Hermes always offers these two; never leave a person without a way out.
            .ifEmpty { listOf(ApprovalChoice.ONCE, ApprovalChoice.DENY) }
        return ApprovalRequest(
            requestId = obj.str("request_id"),
            command = obj.str("command"),
            description = obj.str("description"),
            choices = choices,
        )
    }
}
