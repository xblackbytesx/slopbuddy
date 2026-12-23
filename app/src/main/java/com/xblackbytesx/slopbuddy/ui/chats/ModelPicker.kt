// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.chats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.chats.ChatHub
import com.xblackbytesx.slopbuddy.chats.ModelChoice
import com.xblackbytesx.slopbuddy.data.ChatServer
import com.xblackbytesx.slopbuddy.data.ServerKind
import com.xblackbytesx.slopbuddy.protocol.openai.ModelEntry
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes

/**
 * Every model and persona on every server, in one sheet. On a Converge
 * server personas come first, by title, with their description; models
 * follow by id. The context window shows where the server tells it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPicker(graph: AppGraph, current: ModelChoice?, onPick: (ModelChoice) -> Unit, onAddServer: () -> Unit, onDismiss: () -> Unit) {
    val servers by graph.servers.servers.collectAsStateWithLifecycle()
    val catalog by graph.chatHub.models.collectAsStateWithLifecycle(emptyMap())
    val errors = remember { mutableStateMapOf<String, String>() }
    val attempts = remember { mutableStateMapOf<String, Int>() }
    val list = servers.orEmpty()
    list.forEach { server ->
        val attempt = attempts[server.id] ?: 0
        LaunchedEffect(server.id, attempt) {
            runCatching { graph.chatHub.loadModels(server.id, refresh = attempt > 0) }
                .onSuccess { errors.remove(server.id) }
                .onFailure { errors[server.id] = ChatHub.describeChat(it) }
        }
    }
    @Suppress("DEPRECATION")
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, shape = SlopShapes.sheet, containerColor = Slop.palette.surface) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(key = "title") {
                Text(
                    "Talk with",
                    style = MaterialTheme.typography.titleLarge,
                    color = Slop.palette.ink,
                    modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
                )
            }
            if (servers?.isEmpty() == true) {
                item(key = "none") {
                    Column(Modifier.padding(horizontal = 8.dp)) {
                        Text("Models come from a chat server, and there is none yet.", style = MaterialTheme.typography.bodyMedium, color = Slop.palette.inkMuted)
                        TextButton(onClick = onAddServer) { Text("Add a server") }
                    }
                }
            }
            for (server in list) {
                val models = catalog[server.id]
                item(key = "server-" + server.id) { Heading(server.name) }
                when {
                    errors[server.id] != null -> item(key = "error-" + server.id) {
                        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(errors[server.id].orEmpty(), style = MaterialTheme.typography.bodySmall, color = Slop.palette.attention, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                errors.remove(server.id)
                                attempts[server.id] = (attempts[server.id] ?: 0) + 1
                            }) { Text("Retry") }
                        }
                    }
                    models == null -> item(key = "loading-" + server.id) {
                        CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), strokeWidth = 2.dp)
                    }
                    else -> {
                        val ordered = ordered(models, server.kind)
                        items(ordered, key = { server.id + "/" + it.id }) { entry ->
                            ModelRow(server, entry, selected = current?.serverId == server.id && current.model == entry.id) {
                                onPick(ModelChoice(server.id, entry.id, displayName(entry, server.kind).takeIf { it != entry.id }, entry.contextLength))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Converge: personas first (by title), then models; elsewhere: by id. */
internal fun ordered(models: List<ModelEntry>, kind: ServerKind): List<ModelEntry> =
    if (kind == ServerKind.CONVERGE) {
        models.filter { it.isPersona }.sortedBy { displayName(it, kind).lowercase() } + models.filterNot { it.isPersona }.sortedBy { it.id.lowercase() }
    } else {
        models.sortedBy { it.id.lowercase() }
    }

@Composable
private fun Heading(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = Slop.palette.inkFaint,
        modifier = Modifier.padding(start = 8.dp, top = 14.dp, bottom = 6.dp),
    )
}

@Composable
private fun ModelRow(server: ChatServer, entry: ModelEntry, selected: Boolean, onClick: () -> Unit) {
    val p = Slop.palette
    val name = displayName(entry, server.kind)
    val persona = server.kind == ServerKind.CONVERGE && entry.isPersona
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(SlopShapes.chatInput)
            .background(if (selected) Slop.space.accentSoft else p.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModelPortrait(name, 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = listOfNotNull(
                if (persona) entry.converge?.description?.takeIf { it.isNotBlank() } else entry.id.takeIf { it != name },
                entry.contextLength?.let { shortTokens(it) + " context" },
            ).joinToString(" · ")
            if (detail.isNotEmpty()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = p.inkMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (selected) Icon(Icons.Rounded.Check, contentDescription = "Current", tint = Slop.space.accent)
    }
}
