// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.SettingsKey
import com.xblackbytesx.slopbuddy.ui.agents.AgentsHome
import com.xblackbytesx.slopbuddy.ui.chats.ChatsHome
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.theme.Motion
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import com.xblackbytesx.slopbuddy.ui.theme.Space
import com.xblackbytesx.slopbuddy.ui.theme.SpaceTheme

@Composable
fun HomeScreen(graph: AppGraph) {
    var space by rememberSaveable { mutableStateOf(graph.prefs.lastSpace) }
    val nav = LocalNav.current
    SpaceTheme(space) {
        Box(Modifier.fillMaxSize().background(Slop.space.tint)) {
            Column(Modifier.fillMaxSize()) {
                TopBar(title = null, onBack = null) {
                    IconButton(onClick = { nav.go(SettingsKey) }) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = Slop.palette.inkMuted)
                    }
                }
                AnimatedContent(
                    targetState = space,
                    transitionSpec = {
                        // Agents sit left of Chats; the content slides the way the switch moves.
                        val dir = if (targetState == Space.CHATS) 1 else -1
                        (slideInHorizontally(Motion.slide) { dir * it / 4 } + fadeIn(tween(220))) togetherWith
                            (slideOutHorizontally(Motion.slide) { -dir * it / 4 } + fadeOut(tween(140)))
                    },
                    label = "space",
                    modifier = Modifier.weight(1f),
                ) { s ->
                    when (s) {
                        Space.AGENTS -> AgentsHome(graph)
                        Space.CHATS -> ChatsHome(graph)
                    }
                }
            }
            SpaceSwitch(
                space = space,
                onChange = { space = it; graph.prefs.lastSpace = it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(bottom = 16.dp),
            )
        }
    }
}

/**
 * The switch between the two spaces. Its indicator is a squircle on the
 * Agents side and a pill on the Chats side, and takes the space's color,
 * so the switch itself says which world you are in (decision 11).
 */
@Composable
fun SpaceSwitch(space: Space, onChange: (Space) -> Unit, modifier: Modifier = Modifier) {
    val p = Slop.palette
    val haptics = LocalHapticFeedback.current
    val agents = space == Space.AGENTS
    val segment = 118.dp
    val height = 48.dp
    val pad = 4.dp
    // Read while placing, so sliding never recomposes.
    val x = animateDpAsState(if (agents) 0.dp else segment, Motion.settle(), label = "x")
    val corner by animateDpAsState(if (agents) 14.dp else (height - pad * 2) / 2, Motion.settle(), label = "corner")
    val indicator by animateColorAsState(if (agents) p.agent else p.chat, Motion.gentle(), label = "indicator")
    Box(
        modifier
            .shadow(10.dp, RoundedCornerShape(50), ambientColor = Color.Black.copy(alpha = 0.10f), spotColor = Color.Black.copy(alpha = 0.16f))
            .clip(RoundedCornerShape(50))
            .background(p.raised)
            .padding(pad)
            .height(height - pad * 2)
            .width(segment * 2)
            .selectableGroup(),
    ) {
        Box(
            Modifier
                .offset { IntOffset(x.value.roundToPx(), 0) }
                .width(segment)
                .fillMaxHeight()
                .clip(RoundedCornerShape(corner))
                .background(indicator),
        )
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Start) {
            for (s in Space.entries) {
                val selected = s == space
                val label by animateColorAsState(if (selected) (if (s == Space.AGENTS) p.onAgent else p.onChat) else p.inkMuted, Motion.quick(), label = "label")
                Row(
                    Modifier
                        .width(segment)
                        .fillMaxHeight()
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            interactionSource = null,
                            indication = null,
                            onClick = {
                                if (!selected) {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    onChange(s)
                                }
                            },
                        ),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SpaceGlyph(s, label)
                    Spacer(Modifier.width(8.dp))
                    Text(if (s == Space.AGENTS) "Agents" else "Chats", style = MaterialTheme.typography.labelLarge, color = label)
                }
            }
        }
    }
}

/** A tiny squircle for agents, a tiny circle for chats. */
@Composable
private fun SpaceGlyph(space: Space, color: Color) {
    val shape = if (space == Space.AGENTS) SlopShapes.portrait else RoundedCornerShape(50)
    Box(Modifier.size(10.dp).clip(shape).background(color))
}
