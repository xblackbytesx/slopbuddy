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
import kotlinx.serialization.json.jsonPrimitive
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
    val model: String? = null,
    val title: String? = null,
    @SerialName("started_at") val startedAt: Double? = null,
    @SerialName("last_active") val lastActive: Double? = null,
    @SerialName("message_count") val messageCount: Int? = null,
    @SerialName("tool_call_count") val toolCallCount: Int? = null,
    val preview: String? = null,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    @SerialName("is_internal_child") val isInternalChild: Boolean = false,
)

@Serializable
data class HermesSessionPage(
    val data: List<HermesSession> = emptyList(),
    val limit: Int? = null,
    val offset: Int? = null,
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
    val timestamp: Double? = null,
    val reasoning: String? = null,
    @SerialName("reasoning_content") val reasoningContent: String? = null,
    @SerialName("display_kind") val displayKind: String? = null,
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
            val name = fn?.get("name")?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            obj.str("id") to name
        }

    /** Names of the tools an assistant message asked for. */
    val requestedTools: List<String>
        get() = requestedToolCalls.map { it.second }

    val stableId: String
        get() = (id as? JsonPrimitive)?.contentOrNull ?: "${role}@${timestamp ?: 0.0}"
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
    val replayed: Boolean = false,
)

@Serializable
data class RunStatus(
    @SerialName("run_id") val runId: String? = null,
    val status: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("last_event") val lastEvent: String? = null,
    val error: String? = null,
    val output: String? = null,
    val approval: JsonObject? = null,
) {
    val isTerminal: Boolean get() = status in RunState.TERMINAL
}

object RunState {
    val TERMINAL = setOf("completed", "failed", "cancelled", "interrupted")
}

/** Choices Hermes accepts on POST /v1/runs/{id}/approval. */
enum class ApprovalChoice(val wire: String) {
    ONCE("once"), SESSION("session"), ALWAYS("always"), DENY("deny");

    companion object {
        fun fromWire(value: String): ApprovalChoice? = entries.firstOrNull { it.wire == value }
    }
}

/** One event from GET /v1/runs/{id}/events, with its replay position. */
sealed interface RunEvent {
    val seq: Long?

    data class Delta(override val seq: Long?, val text: String) : RunEvent
    /** Commentary between tool calls; [alreadyStreamed] means the deltas already carried it. */
    data class Interim(override val seq: Long?, val text: String, val alreadyStreamed: Boolean) : RunEvent
    data class Reasoning(override val seq: Long?, val text: String) : RunEvent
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
    data class ApprovalResolved(override val seq: Long?, val choice: String?, val requestId: String?) : RunEvent
    data class Status(override val seq: Long?, val name: String) : RunEvent
    data class Completed(override val seq: Long?, val output: String?) : RunEvent
    data class Failed(override val seq: Long?, val error: String?) : RunEvent
    data class Cancelled(override val seq: Long?, val interrupted: Boolean) : RunEvent
    /** The server dropped old events; the transcript must be reloaded afterwards. */
    data class ReplayTruncated(override val seq: Long?) : RunEvent
    data class Unknown(override val seq: Long?, val name: String, val payload: JsonObject) : RunEvent

    val isTerminal: Boolean
        get() = this is Completed || this is Failed || this is Cancelled
}

/** An approval prompt. [command] arrives already redacted by Hermes. */
data class ApprovalRequest(
    val requestId: String?,
    val command: String?,
    val description: String?,
    val choices: List<ApprovalChoice>,
)

internal fun contentText(content: JsonElement?): String = when (content) {
    null -> ""
    is JsonPrimitive -> content.contentOrNull.orEmpty()
    is JsonArray -> content.mapNotNull { part ->
        val obj = part as? JsonObject ?: return@mapNotNull null
        when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "text", "input_text", "output_text", null -> obj["text"]?.jsonPrimitive?.contentOrNull
            else -> null
        }
    }.joinToString("\n")
    is JsonObject -> content["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
}

internal fun imagePartCount(content: JsonElement?): Int = (content as? JsonArray).orEmpty().count { part ->
    (part as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull in setOf("image_url", "input_image")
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
data class ModelOptions(
    val providers: List<ProviderModels> = emptyList(),
    val model: String? = null,
    val provider: String? = null,
)

@Serializable
data class ProviderModels(
    val slug: String,
    val name: String? = null,
    @SerialName("is_current") val isCurrent: Boolean = false,
    /** Declared in the agent's own config (`providers:` or custom endpoints), not a catalog. */
    @SerialName("is_user_defined") val isUserDefined: Boolean = false,
    val models: List<String> = emptyList(),
)

/** A model for one session's runs: sent as `model` and `provider` with every run. */
@Serializable
data class RunModel(val model: String, val provider: String? = null)

/**
 * A photo sent with a run (decision 37): already shrunk and stripped of
 * metadata by the app, as one of the types Hermes accepts.
 */
class RunImage(val mime: String, val bytes: ByteArray) {
    init { require(mime in TYPES) { "Hermes takes PNG, JPEG, GIF or WebP" } }

    /** As an `image_url` part carries it; also used for OpenAI-compatible chats (decision 38). */
    fun dataUrl(): String = "data:$mime;base64," + java.util.Base64.getEncoder().encodeToString(bytes)

    override fun toString() = "RunImage($mime, ${bytes.size} bytes)"

    companion object {
        val TYPES = setOf("image/png", "image/jpeg", "image/gif", "image/webp")
        /** Hermes refuses more in one message. */
        const val MAX_PER_MESSAGE = 10
    }
}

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
