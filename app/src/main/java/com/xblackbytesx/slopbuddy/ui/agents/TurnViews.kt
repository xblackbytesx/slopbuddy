// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.agents

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xblackbytesx.slopbuddy.agents.Activity
import com.xblackbytesx.slopbuddy.agents.LiveTurn
import com.xblackbytesx.slopbuddy.agents.Phase
import com.xblackbytesx.slopbuddy.agents.Step
import com.xblackbytesx.slopbuddy.agents.TurnPart
import com.xblackbytesx.slopbuddy.data.Agent
import com.xblackbytesx.slopbuddy.ui.common.PhotoChip
import com.xblackbytesx.slopbuddy.ui.common.PhotoThumb
import com.xblackbytesx.slopbuddy.ui.common.Portrait
import com.xblackbytesx.slopbuddy.ui.markdown.Markdown
import com.xblackbytesx.slopbuddy.ui.theme.CodeStyle
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import com.xblackbytesx.slopbuddy.ui.theme.rememberReducedMotion

/**
 * Your words: a soft card on the right. Photos you sent sit above it
 * (decision 37): thumbnails while the turn is live, from the phone's own
 * copies; a chip once only the agent's server has them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun YourTurn(
    text: String,
    modifier: Modifier = Modifier,
    pending: Boolean = false,
    photos: List<String> = emptyList(),
    photoCount: Int = 0,
) {
    Column(
        modifier.fillMaxWidth().padding(start = 48.dp).alpha(if (pending) 0.6f else 1f),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (photos.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                photos.forEach { PhotoThumb(it, if (photos.size == 1) 168.dp else 96.dp) }
            }
        } else if (photoCount > 0) {
            PhotoChip(photoCount)
        }
        if (text.isNotBlank()) {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = Slop.palette.ink,
                modifier = Modifier
                    .clip(SlopShapes.yourTurn)
                    .background(Slop.space.accentSoft)
                    .padding(horizontal = 16.dp, vertical = 11.dp),
            )
        }
    }
}

/**
 * The agent's turn: not a bubble but a document (decision 14), led by the
 * agent's small portrait, with its steps folded into quiet groups.
 */
@Composable
fun AgentTurn(agent: Agent, parts: List<TurnPart>, modifier: Modifier = Modifier, activity: Activity = Activity.IDLE) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Portrait(agent.name, agent.hue, activity, 22.dp)
            Spacer(Modifier.width(8.dp))
            Text(agent.name, style = MaterialTheme.typography.labelMedium, color = Slop.palette.inkMuted)
        }
        parts.forEach { part ->
            when (part) {
                is TurnPart.Prose -> Markdown(part.text)
                is TurnPart.Thinking -> ThinkingPart(part.text)
                is TurnPart.Steps -> StepsPart(part.steps)
            }
        }
    }
}

/** The live part of a turn: what the agent is doing right now. */
@Composable
fun LiveFooter(turn: LiveTurn, onReview: () -> Unit) {
    val p = Slop.palette
    when (turn.phase) {
        Phase.STARTING, Phase.WORKING -> WorkingDots()
        Phase.RECONNECTING -> Note("Reconnecting. The agent keeps working meanwhile.", p.inkMuted)
        Phase.STOPPING -> Note("Stopping…", p.inkMuted)
        Phase.NEEDS_YOU -> Row(
            Modifier
                .fillMaxWidth()
                .clip(SlopShapes.agentCard)
                .background(p.attentionSoft)
                .clickable(onClick = onReview)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).background(p.attention, CircleShape))
            Spacer(Modifier.width(12.dp))
            Text(turn.approval?.answerIn?.let { "Answer this in $it" } ?: "Waiting for your OK", style = MaterialTheme.typography.titleSmall, color = p.ink, modifier = Modifier.weight(1f))
            Text("Review", style = MaterialTheme.typography.labelLarge, color = p.attention)
        }
        Phase.FAILED -> Note(turn.error?.let { "Stopped with a problem: $it" } ?: "Stopped with a problem.", p.attention)
        Phase.STOPPED -> Note("Stopped.", p.inkMuted)
        Phase.DONE -> Unit
    }
}

@Composable
private fun Note(text: String, color: Color) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
}

/** Three soft dots, breathing in turn. Still when animations are off. */
@Composable
fun WorkingDots() {
    val accent = Slop.space.accent
    val reduced = rememberReducedMotion()
    Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (reduced) {
            repeat(3) { Box(Modifier.size(7.dp).background(accent.copy(alpha = 0.6f), CircleShape)) }
        } else {
            val t = rememberInfiniteTransition(label = "dots")
            repeat(3) { i ->
                val a by t.animateFloat(
                    0.2f, 0.9f,
                    infiniteRepeatable(tween(700, delayMillis = i * 180), RepeatMode.Reverse),
                    label = "dot$i",
                )
                Box(Modifier.size(7.dp).graphicsLayer { alpha = a }.background(accent, CircleShape))
            }
        }
    }
}

/** Reasoning, folded to one quiet word until opened. Shared with chats. */
@Composable
fun ThinkingPart(text: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    val p = Slop.palette
    Column(Modifier.animateContentSize()) {
        Row(
            Modifier.clip(SlopShapes.pill).clickable { open = !open }.padding(vertical = 4.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Thinking", style = MaterialTheme.typography.labelMedium, color = p.inkFaint)
            Icon(Icons.Rounded.ExpandMore, null, tint = p.inkFaint, modifier = Modifier.size(18.dp).rotate(if (open) 180f else 0f))
        }
        if (open) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = p.inkMuted, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/**
 * A group of tool calls, folded to one line ("Ran a command, searched the
 * web") so the answer stays the focus. Open it for every step, with what it
 * was asked and what came back.
 */
@Composable
private fun StepsPart(steps: List<Step>) {
    var open by rememberSaveable { mutableStateOf(false) }
    val p = Slop.palette
    val running = steps.any { it.state == Step.State.RUNNING }
    val failed = steps.count { it.state == Step.State.FAILED }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(SlopShapes.agentCard)
            .background(p.surface)
            .animateContentSize(),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (running) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.6.dp, color = Slop.space.accent)
            } else {
                Icon(
                    if (failed > 0) Icons.Rounded.Close else Icons.Rounded.Check, null,
                    tint = if (failed > 0) p.attention else p.inkFaint, modifier = Modifier.size(16.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                summary(steps),
                style = MaterialTheme.typography.bodyMedium,
                color = p.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Rounded.ExpandMore, if (open) "Hide steps" else "Show steps", tint = p.inkFaint, modifier = Modifier.size(20.dp).rotate(if (open) 180f else 0f))
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                steps.forEach { StepRow(it) }
            }
        }
    }
}

@Composable
private fun StepRow(step: Step) {
    val p = Slop.palette
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(humanTool(step.tool), style = MaterialTheme.typography.titleSmall, color = if (step.state == Step.State.FAILED) p.attention else p.ink)
            Spacer(Modifier.width(8.dp))
            Text(step.tool, style = MaterialTheme.typography.labelSmall, color = p.inkFaint)
            step.seconds?.let {
                Spacer(Modifier.weight(1f))
                Text(if (it < 1) "<1 s" else "${it.toInt()} s", style = MaterialTheme.typography.labelSmall, color = p.inkFaint)
            }
        }
        step.detail?.let {
            Text(it, style = CodeStyle, color = p.inkMuted, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        step.result?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = p.inkFaint, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp).widthIn(max = 600.dp))
        }
    }
}

/** "Ran 2 commands and searched the web" style summaries. */
fun summary(steps: List<Step>): String {
    // Grouped by wording (in order of first use), so 3 commands read as one phrase.
    val groups = steps.groupBy { verbOf(it.tool).one }
    val phrases = groups.values.map { list -> verbOf(list.first().tool).phrase(list.size) }
    if (phrases.isEmpty()) return "Steps"
    // One sentence: only its first word keeps a capital.
    val words = phrases.mapIndexed { i, ph -> if (i == 0) ph else ph.replaceFirstChar { it.lowercase() } }
    val text = if (words.size == 1) words[0] else words.dropLast(1).joinToString(", ") + " and " + words.last()
    return text.replaceFirstChar { it.uppercase() }
}

/** Tool names as a person would say them. Unknown tools keep their own name. */
fun humanTool(tool: String): String = verbOf(tool).phrase(1)

private class Verb(val one: String, val many: (Int) -> String) {
    fun phrase(n: Int) = if (n == 1) one else many(n)
}

private fun verbOf(tool: String): Verb {
    val t = tool.lowercase()
    return when {
        t == "terminal" || t.contains("shell") || t.contains("exec") || t.contains("command") -> Verb("Ran a command") { "Ran $it commands" }
        t.contains("search") -> Verb("Searched the web") { "Searched $it times" }
        t.contains("browser") || t.contains("navigate") || t.contains("web_extract") || t.contains("fetch") -> Verb("Looked at a page") { "Looked at $it pages" }
        t.contains("read") -> Verb("Read a file") { "Read $it files" }
        t.contains("write") || t.contains("patch") || t.contains("edit") -> Verb("Changed a file") { "Changed $it files" }
        t.contains("memory") -> Verb("Updated its memory") { "Updated its memory" }
        t.contains("delegate") || t.contains("subagent") -> Verb("Asked a helper") { "Asked $it helpers" }
        t.contains("skill") -> Verb("Used a skill") { "Used $it skills" }
        t.contains("cron") || t.contains("schedule") -> Verb("Scheduled a job") { "Scheduled $it jobs" }
        t.contains("todo") || t.contains("plan") -> Verb("Made a plan") { "Updated the plan" }
        else -> {
            val name = tool.replace('_', ' ').replace('.', ' ').trim().ifEmpty { "a tool" }
            Verb("Used $name") { "Used $name $it times" }
        }
    }
}
