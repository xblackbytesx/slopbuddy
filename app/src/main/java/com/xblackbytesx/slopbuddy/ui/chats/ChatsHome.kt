// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

@file:OptIn(kotlinx.coroutines.FlowPreview::class)

package com.xblackbytesx.slopbuddy.ui.chats

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.data.chat.ChatRow
import com.xblackbytesx.slopbuddy.data.chat.SearchHit
import com.xblackbytesx.slopbuddy.ui.AddServerKey
import com.xblackbytesx.slopbuddy.ui.ChatKey
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.common.EmptyState
import com.xblackbytesx.slopbuddy.ui.common.relativeTime
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/**
 * The Chats space: one list of conversations, newest first, whatever
 * model they are with (decision 23). Search looks through titles and every
 * message on this phone.
 */
@Composable
fun ChatsHome(graph: AppGraph) {
    val servers by graph.servers.servers.collectAsStateWithLifecycle()
    val chats by remember { graph.chats.chats() }.collectAsStateWithLifecycle(null)
    val writing by remember { graph.chatHub.writing }.collectAsStateWithLifecycle(emptySet())
    val nav = LocalNav.current
    LaunchedEffect(Unit) { graph.servers.load() }

    val serverList = servers ?: return
    val chatList = chats ?: return
    // Chats outlive the server they were with (decision 20): only without either is there nothing to show.
    if (serverList.isEmpty() && chatList.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState(
                title = "Chats live here",
                body = "Add a server to talk with your models: Converge, LiteLLM, llama.cpp, or anything else that speaks the OpenAI API.",
                modifier = Modifier.padding(bottom = 80.dp),
            ) {
                Button(
                    onClick = { nav.go(AddServerKey) },
                    shape = SlopShapes.pill,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
                ) { Text("Add a server") }
            }
        }
        return
    }

    val search = rememberTextFieldState()
    var hits by remember { mutableStateOf<List<SearchHit>?>(null) }
    LaunchedEffect(search) {
        snapshotFlow { search.text.toString() }.debounce(150).collectLatest { q ->
            hits = if (q.isBlank()) null else graph.chats.search(q)
        }
    }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<ChatRow?>(null) }
    var deleting by remember { mutableStateOf<ChatRow?>(null) }
    val scope = rememberCoroutineScope()

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item(key = "title") {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Chats", style = MaterialTheme.typography.displaySmall, color = Slop.palette.ink, modifier = Modifier.weight(1f))
                Button(
                    onClick = { nav.go(if (serverList.isEmpty()) AddServerKey else ChatKey(null)) },
                    shape = SlopShapes.pill,
                    contentPadding = PaddingValues(start = 14.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (serverList.isEmpty()) "Add a server" else "New chat")
                }
            }
        }
        if (chatList.isNotEmpty()) {
            item(key = "search") {
                SearchField(search, Modifier.padding(bottom = 8.dp))
            }
        }
        val results = hits
        when {
            results != null && results.isEmpty() -> item(key = "nothing") {
                Text(
                    "Nothing found on this phone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Slop.palette.inkMuted,
                    modifier = Modifier.padding(16.dp),
                )
            }
            results != null -> items(results, key = { "hit-" + it.id }) { hit ->
                ChatRowView(
                    title = hit.title,
                    model = displayName(hit.model, hit.modelTitle),
                    subtitle = snippet(hit.snippet, search.text.toString())?.takeIf { it != hit.title } ?: (displayName(hit.model, hit.modelTitle) + " · " + relativeTime(hit.updatedAt / 1000.0)),
                    writing = hit.id in writing,
                    onClick = { nav.go(ChatKey(hit.id)) },
                    onLongClick = {},
                    modifier = Modifier.animateItem(),
                )
            }
            chatList.isEmpty() -> item(key = "start") {
                Text(
                    "No chats yet. Start one with any of your models.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Slop.palette.inkMuted,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 16.dp),
                )
            }
            else -> items(chatList, key = { it.id }) { chat ->
                Box(Modifier.animateItem()) {
                    ChatRowView(
                        title = chat.title,
                        model = displayName(chat.model, chat.modelTitle),
                        subtitle = displayName(chat.model, chat.modelTitle) + " · " + relativeTime(chat.updatedAt / 1000.0),
                        writing = chat.id in writing,
                        onClick = { nav.go(ChatKey(chat.id)) },
                        onLongClick = { menuFor = chat.id },
                    )
                    DropdownMenu(expanded = menuFor == chat.id, onDismissRequest = { menuFor = null }) {
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menuFor = null; renaming = chat })
                        DropdownMenuItem(text = { Text("Delete", color = Slop.palette.attention) }, onClick = { menuFor = null; deleting = chat })
                    }
                }
            }
        }
    }

    renaming?.let { chat ->
        val field = rememberTextFieldState(chat.title)
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename chat") },
            text = { OutlinedTextField(state = field, lineLimits = TextFieldLineLimits.SingleLine, shape = SlopShapes.chatInput) },
            confirmButton = {
                TextButton(onClick = {
                    val title = field.text.toString().trim()
                    renaming = null
                    if (title.isNotEmpty()) scope.launch { graph.chats.setTitle(chat.id, title) }
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { chat ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this chat?") },
            text = { Text("“${chat.title}” is removed from this phone. There is no other copy.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch { graph.chatHub.delete(chat.id) }
                }) { Text("Delete", color = Slop.palette.attention) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRowView(
    title: String,
    model: String,
    subtitle: String,
    writing: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = Slop.palette
    val haptics = LocalHapticFeedback.current
    Row(
        modifier
            .fillMaxWidth()
            .clip(SlopShapes.chatInput)
            .combinedClickable(onClick = onClick, onLongClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick()
            })
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModelPortrait(model, 40.dp, writing = writing)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (writing) "Writing…" else subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (writing) Slop.space.accent else p.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SearchField(state: TextFieldState, modifier: Modifier = Modifier) {
    val p = Slop.palette
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(SlopShapes.pill)
            .background(p.raised)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = p.inkFaint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (state.text.isEmpty()) Text("Search chats", style = MaterialTheme.typography.bodyLarge, color = p.inkFaint)
            BasicTextField(
                state = state,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = p.ink),
                cursorBrush = SolidColor(Slop.space.accent),
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (state.text.isNotEmpty()) {
            IconButton(onClick = { state.clearText() }) {
                Icon(Icons.Rounded.Close, contentDescription = "Clear search", tint = p.inkMuted)
            }
        } else {
            Spacer(Modifier.width(12.dp))
        }
    }
}

private val SPACES = Regex("\\s+")

/** The words around the first match, on one line: "…cheapest about three weeks ahead…". */
internal fun snippet(text: String?, query: String): String? {
    if (text == null) return null
    val flat = text.replace(SPACES, " ").trim()
    val at = flat.indexOf(query.trim(), ignoreCase = true)
    if (at < 0) return flat.take(80)
    val start = (at - 30).coerceAtLeast(0).let { s -> if (s == 0) 0 else flat.indexOf(' ', s).takeIf { it in s until at }?.plus(1) ?: s }
    val end = (at + query.length + 50).coerceAtMost(flat.length)
    return (if (start > 0) "…" else "") + flat.substring(start, end).trim() + (if (end < flat.length) "…" else "")
}
