package com.xblackbytesx.slopbuddy.protocol.openai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** `GET /v1/models`. */
@Serializable
data class ModelList(val data: List<ModelEntry> = emptyList())

/**
 * One model the key may use. [contextLength] is the window in tokens when
 * the server says (Converge, OpenRouter, vLLM's `max_model_len` is not read).
 * [converge] is Converge's own extra: whether this is a plain model or a
 * persona, and a persona's title and description.
 */
@Serializable
data class ModelEntry(
    val id: String,
    @SerialName("owned_by") val ownedBy: String? = null,
    @SerialName("context_length") val contextLength: Int? = null,
    val converge: ConvergeInfo? = null,
) {
    val isPersona: Boolean get() = converge?.kind == "persona"
}

@Serializable
data class ConvergeInfo(val kind: String? = null, val title: String? = null, val description: String? = null)

/** A message as the chat completions API takes it. */
@Serializable
data class ChatMessage(val role: String, val content: String) {
    companion object {
        const val USER = "user"
        const val ASSISTANT = "assistant"
        const val SYSTEM = "system"
    }
}

/** No default on purpose: Wire.json leaves defaults out, and this one must be sent. */
@Serializable
data class StreamOptions(@SerialName("include_usage") val includeUsage: Boolean)

@Serializable
data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val stream: Boolean,
    @SerialName("stream_options") val streamOptions: StreamOptions? = null,
    @SerialName("max_tokens") val maxTokens: Int? = null,
)

@Serializable
data class Usage(
    @SerialName("prompt_tokens") val promptTokens: Int? = null,
    @SerialName("completion_tokens") val completionTokens: Int? = null,
    @SerialName("total_tokens") val totalTokens: Int? = null,
)

/**
 * The text of a message or a stream delta. Reasoning arrives as
 * `reasoning_content` (llama.cpp, DeepSeek, vLLM) or `reasoning`
 * (OpenRouter); both are read.
 */
@Serializable
data class ChatDelta(
    val content: String? = null,
    @SerialName("reasoning_content") val reasoningContent: String? = null,
    val reasoning: String? = null,
) {
    val thinking: String? get() = reasoningContent ?: reasoning
}

@Serializable
data class ChunkChoice(
    val delta: ChatDelta? = null,
    val message: ChatDelta? = null,
    @SerialName("finish_reason") val finishReason: String? = null,
)

/** One streamed chunk, or a whole non-streamed answer (same shape, `message` instead of `delta`). */
@Serializable
data class ChatChunk(
    val choices: List<ChunkChoice> = emptyList(),
    val usage: Usage? = null,
    val model: String? = null,
)

/** What a streamed answer is made of, in arrival order. */
sealed interface ChatEvent {
    data class Text(val text: String) : ChatEvent
    data class Thinking(val text: String) : ChatEvent
    data class Tokens(val usage: Usage) : ChatEvent
    /** [reason]: "stop", "length" (cut off by max tokens), "content_filter", ... */
    data class Finished(val reason: String?) : ChatEvent
}
