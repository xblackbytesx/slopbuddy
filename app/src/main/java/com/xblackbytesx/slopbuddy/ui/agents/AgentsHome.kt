// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

@file:OptIn(ExperimentalSharedTransitionApi::class)

package com.xblackbytesx.slopbuddy.ui.agents

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.agents.Activity
import com.xblackbytesx.slopbuddy.agents.abilities
import com.xblackbytesx.slopbuddy.data.Agent
import com.xblackbytesx.slopbuddy.ui.AddAgentKey
import com.xblackbytesx.slopbuddy.ui.AgentKey
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.LocalSharedScope
import com.xblackbytesx.slopbuddy.ui.common.EmptyState
import com.xblackbytesx.slopbuddy.ui.common.Portrait
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
fun AgentsHome(graph: AppGraph) {
    val agents by graph.hub.agents.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val list = agents ?: return // still loading: a few ms, nothing to show
    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState(
                title = "Your agents live here",
                body = "Connect a Hermes or Odysseus agent and hand it work. It keeps going while you do other things, and asks before anything risky.",
                modifier = Modifier.padding(bottom = 80.dp),
            ) {
                Button(
                    onClick = { nav.go(AddAgentKey) },
                    shape = SlopShapes.agentInput,
                    contentPadding = PaddingValues(horizontal = 22.dp, vertical = 14.dp),
                ) { Text("Connect an agent") }
            }
        }
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "title") {
            Text(
                "Agents",
                style = MaterialTheme.typography.displaySmall,
                color = Slop.palette.ink,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
            )
        }
        items(list, key = { it.id }) { agent ->
            AgentCard(graph, agent, Modifier.animateItem()) { nav.go(AgentKey(agent.id)) }
        }
        item(key = "add") {
            TextButton(onClick = { nav.go(AddAgentKey) }, modifier = Modifier.padding(top = 4.dp)) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Connect another agent")
            }
        }
    }
}

@Composable
private fun AgentCard(graph: AppGraph, agent: Agent, modifier: Modifier, onClick: () -> Unit) {
    val activity by remember(agent.id) { graph.hub.activity(agent.id) }.collectAsStateWithLifecycle(Activity.IDLE)
    val p = Slop.palette
    Row(
        modifier
            .fillMaxWidth()
            .clip(SlopShapes.agentCard)
            .background(p.raised)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Portrait(agent.name, agent.hue, activity, 52.dp, Modifier.sharedPortrait(agent.id))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(agent.name, style = MaterialTheme.typography.titleLarge, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(
                when (activity) {
                    Activity.IDLE -> hostOf(agent)
                    Activity.WORKING -> "Working"
                    Activity.NEEDS_YOU -> "Needs you"
                },
                style = MaterialTheme.typography.bodySmall,
                color = when (activity) {
                    Activity.NEEDS_YOU -> p.attention
                    Activity.WORKING -> Slop.space.accent
                    Activity.IDLE -> p.inkMuted
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

fun hostOf(agent: Agent): String {
    val url = agent.baseUrl.toHttpUrlOrNull() ?: return agent.baseUrl
    return url.host + (agent.profile?.let { " · $it" } ?: "") + if (agent.abilities.limited) " · Limited" else ""
}

/** The portrait flies between the agent list and the agent page. */
@Composable
fun Modifier.sharedPortrait(agentId: String): Modifier {
    val shared = LocalSharedScope.current ?: return this
    // Always inside a Navigation 3 entry, which provides the scope.
    val animated: AnimatedVisibilityScope = LocalNavAnimatedContentScope.current
    return with(shared) {
        this@sharedPortrait.sharedBounds(
            rememberSharedContentState("portrait-$agentId"),
            animatedVisibilityScope = animated,
        )
    }
}
