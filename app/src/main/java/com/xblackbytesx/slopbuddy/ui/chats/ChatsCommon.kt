// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.chats

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.xblackbytesx.slopbuddy.agents.Activity
import com.xblackbytesx.slopbuddy.data.AgentStore
import com.xblackbytesx.slopbuddy.data.ServerKind
import com.xblackbytesx.slopbuddy.protocol.openai.ModelEntry
import com.xblackbytesx.slopbuddy.ui.common.Portrait

/**
 * A model's face in the Chats space: a circle (decision 23) with the
 * initial of its name. The color comes from the name, so a model looks the
 * same in every chat.
 */
@Composable
fun ModelPortrait(name: String, size: Dp, modifier: Modifier = Modifier, writing: Boolean = false) {
    Portrait(
        name = name,
        hue = hueOf(name),
        activity = if (writing) Activity.WORKING else Activity.IDLE,
        size = size,
        modifier = modifier,
        shape = CircleShape,
    )
}

fun hueOf(name: String): Int = name.lowercase().fold(7) { h, c -> h * 31 + c.code }.mod(AgentStore.HUES)

/**
 * How a model is called on screen: a Converge persona by its title, a
 * model by the last part of its id ("local/qwen3-30b" reads "qwen3-30b").
 */
fun displayName(model: String, title: String?): String =
    title?.takeIf { it.isNotBlank() } ?: model.substringAfterLast('/').ifBlank { model }

fun displayName(entry: ModelEntry, kind: ServerKind): String =
    displayName(entry.id, if (kind == ServerKind.CONVERGE) entry.converge?.title else null)

/** 32768 reads "32K", 1048576 reads "1M". */
fun shortTokens(n: Int): String = when {
    n >= 1_000_000 -> "${trim(n / 1_048_576.0)}M"
    n >= 1_000 -> "${trim(n / 1_024.0)}K"
    else -> n.toString()
}

private fun trim(v: Double): String {
    val rounded = if (v >= 10) Math.round(v).toDouble() else Math.round(v * 10) / 10.0
    return if (rounded % 1.0 == 0.0) rounded.toLong().toString() else rounded.toString()
}
