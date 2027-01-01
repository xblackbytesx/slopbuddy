// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.odysseus

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

// Odysseus's wire types, as its web app uses them (v1.0.4). These are not a
// promised API, so every field is optional and unknown ones are ignored.

/** `GET /api/auth/status`, which answers without signing in. */
@Serializable
data class OdysseusAuthStatus(
    /** Missing before late 2026. */
    @SerialName("auth_enabled") val authEnabled: Boolean? = null,
    /** Whether there are accounts. Every version says so, which makes it how an Odysseus is recognized. */
    val configured: Boolean? = null,
)

/** `GET /api/companion/info`. [owner] is the account this connection acts for. */
@Serializable
data class OdysseusInfo(val name: String? = null, val version: String? = null, val owner: String? = null)

@Serializable
data class OdysseusSession(
    val id: String,
    val name: String? = null,
    val archived: Boolean = false,
    @SerialName("is_important") val isImportant: Boolean = false,
    @SerialName("last_message_at") val lastMessageAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class OdysseusHistory(val history: List<OdysseusMessage> = emptyList(), val name: String? = null, val total: Int = 0)

@Serializable
data class OdysseusMessage(val role: String = "", val content: JsonElement? = null, val metadata: JsonObject? = null) {
    val text: String get() = (content as? JsonPrimitive)?.contentOrNull.orEmpty()
    val toolEvents: List<JsonObject> get() = (metadata?.get("tool_events") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

    /** The approval this message ended in, answered or not. */
    val approvalCard: JsonObject? get() = toolEvents.mapNotNull { it.obj("ask_user") }.lastOrNull { it.isApproval }
}

@Serializable
data class OdysseusModels(val endpoints: List<OdysseusEndpointModels> = emptyList())

@Serializable
data class OdysseusEndpointModels(
    @SerialName("endpoint_id") val id: String,
    val name: String? = null,
    @SerialName("endpoint_url") val url: String? = null,
    val models: List<String> = emptyList(),
)

/** `GET /api/default-chat`; empty strings when the account has no default. */
@Serializable
data class OdysseusDefaultChat(@SerialName("endpoint_id") val endpointId: String? = null, val model: String? = null)

@Serializable data class OdysseusTasks(val tasks: List<OdysseusTask> = emptyList())

/** One of `GET /api/tasks?include_last_run=true`. */
@Serializable
data class OdysseusTask(
    val id: String,
    val name: String? = null,
    val prompt: String? = null,
    /** "once", "daily", "weekly", "monthly" or "cron". */
    val schedule: String? = null,
    /** "HH:MM" in [timezone], as are [scheduledDay] and [cronExpression]. */
    @SerialName("scheduled_time") val scheduledTime: String? = null,
    /** 0 is Monday for a weekly task, the day of the month for a monthly one. */
    @SerialName("scheduled_day") val scheduledDay: Int? = null,
    @SerialName("cron_expression") val cronExpression: String? = null,
    /** null means UTC. */
    val timezone: String? = null,
    /** "schedule", "event" or "webhook". */
    @SerialName("trigger_type") val triggerType: String? = null,
    @SerialName("trigger_event") val triggerEvent: String? = null,
    @SerialName("trigger_count") val triggerCount: Int? = null,
    @SerialName("next_run") val nextRun: String? = null,
    @SerialName("last_run") val lastRun: String? = null,
    /** "active", "paused" or "completed". */
    val status: String? = null,
    @SerialName("output_target") val outputTarget: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("needs_permission") val needsPermission: Boolean = false,
    @SerialName("is_builtin") val isBuiltin: Boolean = false,
    /** "queued", "running", "success", "error", "skipped" or "aborted". */
    @SerialName("last_run_status") val lastRunStatus: String? = null,
    /** At most 500 characters, and the error when it failed. */
    @SerialName("last_run_result") val lastRunResult: String? = null,
)

@Serializable data class OdysseusCreated(val id: String, val name: String? = null)
@Serializable data class OdysseusStreamStatus(val status: String? = null)
@Serializable data class OdysseusStopped(val stopped: Boolean = false)
@Serializable data class OdysseusUploads(val files: List<OdysseusUpload> = emptyList())
@Serializable data class OdysseusUpload(val id: String)

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

/** A question before an action, not one the agent asks to know what you want. */
internal val JsonObject.isApproval: Boolean get() = str("kind") == "tool_approval"

/** Odysseus writes UTC times, mostly without saying so. */
internal fun odysseusTime(text: String?): Instant? = try {
    when {
        text.isNullOrBlank() -> null
        text.endsWith("Z") || OFFSET.containsMatchIn(text) -> OffsetDateTime.parse(text).toInstant()
        else -> LocalDateTime.parse(text).toInstant(ZoneOffset.UTC)
    }
} catch (e: DateTimeParseException) {
    null
}

private val OFFSET = Regex("[+-]\\d\\d:\\d\\d$")
