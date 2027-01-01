// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.hermes

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

// Shapes follow hermes-agent gateway/platforms/api_server*.py (v1.0.0,
// 2026-12). Every field is optional: an older or newer Hermes that drops or
// adds one must still render (decision 7).

@Serializable
data class HermesHealth(
    val status: String? = null,
    val platform: String? = null,
    val version: String? = null,
)

@Serializable
data class HermesCapabilities(
    val platform: String? = null,
    val model: String? = null,
    val auth: Auth? = null,
    val features: Map<String, JsonElement> = emptyMap(),
) {
    @Serializable
    data class Auth(val type: String? = null, val required: Boolean? = null)

    fun has(feature: String): Boolean = (features[feature] as? JsonPrimitive)?.booleanOrNull == true

    /** What M1 needs; an agent missing any of these is refused at connect time. */
    val missingForSlopBuddy: List<String>
        get() = REQUIRED.filterNot(::has)

    companion object {
        val REQUIRED = listOf("run_submission", "run_events_sse", "run_stop", "run_approval_response", "session_resources")
    }
}

@Serializable
data class HermesSession(
    val id: String,
    val source: String? = null,
    val title: String? = null,
    @SerialName("started_at") val startedAt: Double? = null,
    @SerialName("last_active") val lastActive: Double? = null,
    val preview: String? = null,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    @SerialName("is_internal_child") val isInternalChild: Boolean = false,
)

@Serializable
data class HermesSessionPage(
    val data: List<HermesSession> = emptyList(),
    @SerialName("has_more") val hasMore: Boolean = false,
)

@Serializable
internal data class HermesSessionEnvelope(val session: HermesSession)

@Serializable
data class HermesMessage(
    val id: JsonElement? = null,
    val role: String,
    val content: JsonElement? = null,
    @SerialName("tool_name") val toolName: String? = null,
    @SerialName("tool_calls") val toolCalls: JsonElement? = null,
    @SerialName("tool_call_id") val toolCallId: String? = null,
    val reasoning: String? = null,
    @SerialName("reasoning_content") val reasoningContent: String? = null,
) {
    /** Plain text of [content], whether a string or OpenAI-style content parts. */
    val text: String
        get() = contentText(content)

    /**
     * Photos sent with this message (decision 37). Hermes keeps them on the
     * server and notes each one in the text as `[Image attached at: path]`;
     * the parts may also still be listed. [photoText] is the text without
     * those notes.
     */
    val photoCount: Int
        get() = maxOf(imagePartCount(content), PhotoNotes.count(text))

    val photoText: String
        get() = PhotoNotes.strip(text)

    /** The tool calls an assistant message made: (call id, tool name). */
    val requestedToolCalls: List<Pair<String?, String>>
        get() = (toolCalls as? JsonArray).orEmpty().mapNotNull { call ->
            val obj = call as? JsonObject ?: return@mapNotNull null
            val fn = obj["function"] as? JsonObject
            val name = fn?.str("name") ?: return@mapNotNull null
            obj.str("id") to name
        }

    /** Hermes's own id for the message, when it gives one. */
    val savedId: String?
        get() = (id as? JsonPrimitive)?.contentOrNull
}

@Serializable
data class HermesMessagePage(
    val data: List<HermesMessage> = emptyList(),
    @SerialName("session_id") val sessionId: String? = null,
)

@Serializable
data class RunAccepted(
    @SerialName("run_id") val runId: String,
    val status: String? = null,
)

@Serializable
data class RunStatus(
    @SerialName("run_id") val runId: String? = null,
    val status: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
    val error: String? = null,
    val output: String? = null,
) {
    val isTerminal: Boolean get() = status in RunState.TERMINAL
}

object RunState {
    val TERMINAL = setOf("completed", "failed", "cancelled", "interrupted")
}

internal fun contentText(content: JsonElement?): String = when (content) {
    null -> ""
    is JsonPrimitive -> content.contentOrNull.orEmpty()
    is JsonArray -> content.mapNotNull { part ->
        val obj = part as? JsonObject ?: return@mapNotNull null
        when (obj.str("type")) {
            "text", "input_text", "output_text", null -> obj.str("text")
            else -> null
        }
    }.joinToString("\n")
    is JsonObject -> content.str("text").orEmpty()
}

internal fun imagePartCount(content: JsonElement?): Int = (content as? JsonArray).orEmpty().count { part ->
    (part as? JsonObject)?.str("type") in setOf("image_url", "input_image")
}

/** Hermes's notes for photos in a saved message: `[Image attached at: …]` or `[Image attached: …]`. */
object PhotoNotes {
    private val NOTE = Regex("""^\[Image attached(?: at)?: [^\n]*]$""")

    fun count(text: String): Int = text.lineSequence().count { NOTE.matches(it.trim()) }

    fun strip(text: String): String =
        text.lines().filterNot { NOTE.matches(it.trim()) }.joinToString("\n").trimEnd()
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

/**
 * GET /api/model/options: the agent's model picker inventory (decision 33),
 * per provider it can use. [model] and [provider] are the agent's default.
 */
@Serializable
data class HermesModelOptions(
    val providers: List<HermesProviderModels> = emptyList(),
    val model: String? = null,
    val provider: String? = null,
)

@Serializable
data class HermesProviderModels(
    val slug: String,
    val name: String? = null,
    @SerialName("is_current") val isCurrent: Boolean = false,
    /** Declared in the agent's own config (`providers:` or custom endpoints), not a catalog. */
    @SerialName("is_user_defined") val isUserDefined: Boolean = false,
    val models: List<String> = emptyList(),
)

/** A scheduled job (decision 34), as GET /api/jobs gives it. Times are ISO-8601 strings. */
@Serializable
data class HermesJob(
    val id: String,
    val name: String? = null,
    val prompt: String? = null,
    @SerialName("schedule_display") val scheduleDisplay: String? = null,
    val enabled: Boolean = true,
    /** scheduled, paused, completed or error. */
    val state: String? = null,
    @SerialName("next_run_at") val nextRunAt: String? = null,
    @SerialName("last_run_at") val lastRunAt: String? = null,
    /** ok or error, after the first run. */
    @SerialName("last_status") val lastStatus: String? = null,
    @SerialName("last_error") val lastError: String? = null,
    /** Where results go: "local" (kept on the agent's server), "origin", or a platform target. */
    val deliver: JsonElement? = null,
    val repeat: Repeat? = null,
    val model: String? = null,
    @SerialName("live_execution") val liveExecution: JsonElement? = null,
) {
    @Serializable
    data class Repeat(val times: Int? = null, val completed: Int = 0)

    val isPaused: Boolean get() = state == "paused" || !enabled
    val isRunning: Boolean get() = liveExecution != null && liveExecution !is JsonNull

    /** The delivery targets as plain strings. */
    val deliverTargets: List<String>
        get() = when (val d = deliver) {
            null, is JsonNull -> emptyList()
            is JsonPrimitive -> d.contentOrNull?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            is JsonArray -> d.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            else -> emptyList()
        }
}

@Serializable
data class HermesJobList(val jobs: List<HermesJob> = emptyList())

@Serializable
data class HermesJobEnvelope(val job: HermesJob)
