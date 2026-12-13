// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol.openai

import com.xblackbytesx.slopbuddy.protocol.hermes.RunImage
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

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

/**
 * A message as the chat completions API takes it. With [images] (SlopBuddy
 * decision 38) `content` becomes parts: the text (left out when blank),
 * then one `image_url` part per photo as a data URL. Without, it is the
 * plain string every server understands.
 */
@Serializable(with = ChatMessageSerializer::class)
data class ChatMessage(val role: String, val content: String, val images: List<RunImage> = emptyList()) {
    companion object {
        const val USER = "user"
        const val ASSISTANT = "assistant"
        const val SYSTEM = "system"
    }
}

/** Writes [ChatMessage] in the shape above; messages are only ever sent, never read back. */
object ChatMessageSerializer : KSerializer<ChatMessage> {
    override val descriptor: SerialDescriptor = JsonObject.serializer().descriptor

    override fun serialize(encoder: Encoder, value: ChatMessage) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("ChatMessage is JSON only")
        json.encodeJsonElement(
            buildJsonObject {
                put("role", value.role)
                if (value.images.isEmpty()) {
                    put("content", value.content)
                } else {
                    putJsonArray("content") {
                        if (value.content.isNotBlank()) addJsonObject { put("type", "text"); put("text", value.content) }
                        for (image in value.images) {
                            addJsonObject {
                                put("type", "image_url")
                                putJsonObject("image_url") { put("url", image.dataUrl()) }
                            }
                        }
                    }
                }
            },
        )
    }

    override fun deserialize(decoder: Decoder): ChatMessage {
        val json = decoder as? JsonDecoder ?: throw SerializationException("ChatMessage is JSON only")
        val o = json.decodeJsonElement().jsonObject
        return ChatMessage(o["role"]?.jsonPrimitive?.content.orEmpty(), (o["content"] as? JsonPrimitive)?.content.orEmpty())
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
