// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.common

import android.text.format.DateUtils
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xblackbytesx.slopbuddy.R
import com.xblackbytesx.slopbuddy.agents.Activity
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.theme.FrauncesDisplay
import com.xblackbytesx.slopbuddy.ui.theme.Motion
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import com.xblackbytesx.slopbuddy.ui.theme.rememberReducedMotion

/** Sir SlopALot. Used sparingly: empty states and the add-agent hint (decision 17). */
@Composable
fun SirSlopALot(size: Dp, modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.sir_slopalot),
        contentDescription = "Sir SlopALot",
        modifier = modifier.size(size),
    )
}

/**
 * An agent's face: a squircle with its initial in the title serif. The ring
 * around it is the agent's state, readable without words (decision 11):
 * none when idle, a slow breathing ring while it works, a steady
 * terracotta ring with a dot when it needs you.
 */
@Composable
fun Portrait(
    name: String,
    hue: Int,
    activity: Activity,
    size: Dp,
    modifier: Modifier = Modifier,
    /** Squircle for agents, circle for chats (decision 11). */
    shape: Shape = SlopShapes.portrait,
) {
    val p = Slop.palette
    val color = p.portraits[hue.mod(p.portraits.size)]
    val reduced = rememberReducedMotion()
    // The loop exists only while the agent works, and is read in the draw
    // phase: breathing never recomposes anything.
    val breath: State<Float> = if (activity == Activity.WORKING && !reduced) {
        rememberInfiniteTransition(label = "breath").animateFloat(
            initialValue = 0.25f,
            targetValue = 0.85f,
            animationSpec = infiniteRepeatable(tween(Motion.BREATH_MS, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "breathAlpha",
        )
    } else {
        StaticBreath
    }
    val ringGap = size * 0.07f
    val ringWidth = size * 0.045f
    Box(
        modifier
            .size(size + (ringGap + ringWidth) * 2)
            .semantics {
                contentDescription = when (activity) {
                    Activity.IDLE -> name
                    Activity.WORKING -> "$name, working"
                    Activity.NEEDS_YOU -> "$name, needs you"
                }
            }
            .drawBehind {
                val stroke = ringWidth.toPx()
                val inset = stroke / 2
                val ringColor = when (activity) {
                    Activity.IDLE -> Color.Transparent
                    Activity.WORKING -> color.copy(alpha = breath.value)
                    Activity.NEEDS_YOU -> p.attention
                }
                if (ringColor != Color.Transparent) {
                    val outline = shape.createOutline(
                        Size(this.size.width - stroke, this.size.height - stroke), layoutDirection, this,
                    )
                    drawContext.transform.translate(inset, inset)
                    drawOutline(outline, ringColor, style = Stroke(stroke))
                    drawContext.transform.translate(-inset, -inset)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(size).background(color.copy(alpha = if (p.isDark) 0.22f else 0.16f), shape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = name.trim().firstOrNull()?.uppercase() ?: "?",
                color = color,
                fontFamily = FrauncesDisplay,
                fontWeight = FontWeight(600),
                fontSize = (size.value * 0.44f).sp,
            )
        }
        if (activity == Activity.NEEDS_YOU) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(size * 0.26f)
                    .border(2.dp, p.background, CircleShape)
                    .background(p.attention, CircleShape),
            )
        }
    }
}

/** A plain top bar: back, title, actions. No elevation; content scrolls under nothing. */
@Composable
fun TopBar(title: String?, onBack: (() -> Unit)? = LocalNav.current::back, actions: @Composable () -> Unit = {}) {
    Row(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .height(56.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Slop.palette.ink)
            }
        } else {
            Spacer(Modifier.width(12.dp))
        }
        if (title != null) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = Slop.palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(0.dp), content = { actions() })
    }
}

/** A calm empty state with Sir SlopALot. */
@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(modifier.padding(horizontal = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        SirSlopALot(96.dp)
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, color = Slop.palette.ink)
        Spacer(Modifier.height(8.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = Slop.palette.inkMuted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        action()
    }
}

/** "just now", "5 min. ago", "yesterday" from epoch seconds. */
fun relativeTime(epochSeconds: Double?, now: Long = System.currentTimeMillis()): String {
    if (epochSeconds == null) return ""
    val millis = (epochSeconds * 1000).toLong()
    if (now - millis < 60_000) return "just now"
    return DateUtils.getRelativeTimeSpanString(millis, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}

private val StaticBreath: State<Float> = mutableFloatStateOf(0.6f)
