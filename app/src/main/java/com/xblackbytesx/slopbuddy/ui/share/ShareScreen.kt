package com.xblackbytesx.slopbuddy.ui.share

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.agents.Activity
import com.xblackbytesx.slopbuddy.agents.describe
import com.xblackbytesx.slopbuddy.data.Agent
import com.xblackbytesx.slopbuddy.data.chat.ChatRow
import com.xblackbytesx.slopbuddy.protocol.hermes.HermesSession
import com.xblackbytesx.slopbuddy.share.Draft
import com.xblackbytesx.slopbuddy.ui.AgentKey
import com.xblackbytesx.slopbuddy.ui.ChatKey
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.SessionKey
import com.xblackbytesx.slopbuddy.ui.chats.ModelPortrait
import com.xblackbytesx.slopbuddy.ui.common.EmptyState
import com.xblackbytesx.slopbuddy.ui.common.PhotoThumb
import com.xblackbytesx.slopbuddy.ui.common.Portrait
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.common.relativeTime
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import com.xblackbytesx.slopbuddy.ui.theme.Space
import com.xblackbytesx.slopbuddy.ui.theme.SpaceTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** An agent's latest sessions, for "Send to…". */
data class Recent(val sessions: List<HermesSession> = emptyList(), val loading: Boolean = true, val error: String? = null)

class ShareViewModel(private val graph: AppGraph, draftId: String) : ViewModel() {
    val draft: StateFlow<Draft?> = graph.drafts.draft(draftId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, graph.drafts.current(draftId))

    private val _recent = MutableStateFlow<Map<String, Recent>>(emptyMap())
    val recent: StateFlow<Map<String, Recent>> = _recent.asStateFlow()

    /** The latest chats; [RECENT] of them. */
    val chats: StateFlow<List<ChatRow>> = graph.chats.chats().map { it.take(RECENT) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            graph.agents.load()
            graph.servers.load()
            val agents = graph.hub.agents.filterNotNull().first()
            agents.forEach { agent ->
                _recent.update { it + (agent.id to Recent()) }
                launch {
                    val result = runCatching {
                        graph.hub.client(agent.id).sessions(limit = RECENT * 2).data
                            .filterNot { it.isInternalChild || it.archived }
                            .take(RECENT)
                    }
                    _recent.update {
                        it + (agent.id to result.fold({ s -> Recent(s, loading = false) }, { e -> Recent(loading = false, error = describe(e)) }))
                    }
                }
            }
        }
    }

    companion object { const val RECENT = 5 }
}

/**
 * "Send to…" (decision 36): pick an agent session or a chat for what you
 * shared. The share then fills that message box; you send it yourself.
 * Photos go to agents only: chats keep no images yet.
 */
@Composable
fun ShareScreen(graph: AppGraph, draftId: String) {
    val nav = LocalNav.current
    val vm: ShareViewModel = viewModel(key = "share/$draftId") { ShareViewModel(graph, draftId) }
    val draft by vm.draft.collectAsStateWithLifecycle()
    val recent by vm.recent.collectAsStateWithLifecycle()
    val chats by vm.chats.collectAsStateWithLifecycle()
    val agents by graph.hub.agents.collectAsStateWithLifecycle()
    val servers by graph.servers.servers.collectAsStateWithLifecycle()
    val p = Slop.palette

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
        TopBar(title = "Send to…")
        val d = draft
        if (d == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState("This share is gone", "It was already used, or the phone cleared it. Share it again from the other app.")
            }
            return@Column
        }
        val agentList = agents.orEmpty()
        val hasPhotos = d.photos.isNotEmpty() || d.preparing > 0
        // Picking waits for the photos, so the message box gets all of them.
        val ready = d.preparing == 0
        val showChats = !servers.isNullOrEmpty() && !hasPhotos
        if (agentList.isEmpty() && !showChats) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(
                    if (hasPhotos) "No agent to send photos to" else "Nowhere to send this yet",
                    if (hasPhotos) "Photos go to agents. Add one in SlopBuddy first." else "Add an agent or a chat server in SlopBuddy first.",
                )
            }
            return@Column
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "preview") { SharePreview(d) }
            for (agent in agentList) {
                item(key = "agent:${agent.id}") { AgentHeader(agent) }
                item(key = "new:${agent.id}") {
                    TargetRow(
                        title = "New session",
                        subtitle = null,
                        leading = { NewIcon(SlopShapes.portrait) },
                        enabled = ready,
                        onClick = { nav.replaceWith(AgentKey(agent.id), SessionKey(agent.id, null, d.id)) },
                    )
                }
                val r = recent[agent.id] ?: Recent()
                if (r.error != null) {
                    item(key = "err:${agent.id}") { Quiet("Couldn't load ${agent.name}'s sessions. A new session still works.") }
                } else if (!r.loading) {
                    items(r.sessions, key = { "s:${agent.id}:${it.id}" }) { s ->
                        TargetRow(
                            title = s.title?.takeIf { it.isNotBlank() } ?: s.preview?.takeIf { it.isNotBlank() } ?: "Untitled session",
                            subtitle = relativeTime(s.lastActive ?: s.startedAt),
                            leading = null,
                            enabled = ready,
                            onClick = { nav.replaceWith(AgentKey(agent.id), SessionKey(agent.id, s.id, d.id)) },
                        )
                    }
                }
            }
            if (showChats) {
                item(key = "chats") {
                    SpaceTheme(Space.CHATS) { SectionLabel("Chats", Modifier.padding(top = 20.dp, bottom = 4.dp)) }
                }
                item(key = "newchat") {
                    SpaceTheme(Space.CHATS) {
                        TargetRow("New chat", null, leading = { NewIcon(androidx.compose.foundation.shape.CircleShape) }, enabled = ready, onClick = { nav.replaceWith(ChatKey(null, d.id)) })
                    }
                }
                items(chats, key = { "c:${it.id}" }) { c ->
                    SpaceTheme(Space.CHATS) {
                        TargetRow(
                            title = c.title,
                            subtitle = c.modelTitle ?: c.model,
                            leading = { ModelPortrait(c.model, 32.dp) },
                            enabled = ready,
                            onClick = { nav.replaceWith(ChatKey(c.id, d.id)) },
                        )
                    }
                }
            } else if (hasPhotos && !servers.isNullOrEmpty()) {
                item(key = "nochats") { Quiet("Photos go to agents. Chats can take the text alone: share it without the photos.") }
            }
        }
    }
}

/** What is being shared: the text's start and the photos. */
@Composable
private fun SharePreview(d: Draft) {
    val p = Slop.palette
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(SlopShapes.agentCard)
            .background(p.raised)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (d.text.isNotBlank()) {
            Text(d.text, style = MaterialTheme.typography.bodyMedium, color = p.ink, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        if (d.photos.isNotEmpty() || d.preparing > 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                d.photos.take(4).forEach { PhotoThumb(it.path, 56.dp) }
                val more = d.photos.size - 4
                if (more > 0) Text("+$more", style = MaterialTheme.typography.labelLarge, color = p.inkMuted)
            }
            val note = buildList {
                if (d.preparing > 0) add("Preparing ${if (d.preparing == 1) "a photo" else "${d.preparing} photos"}…")
                add("Location and camera details are removed before anything is sent.")
            }.joinToString(" ")
            Text(note, style = MaterialTheme.typography.bodySmall, color = p.inkMuted)
        }
        if (d.skipped > 0) {
            Text(
                if (d.skipped == 1) "One item couldn't be read as a photo and was left out." else "${d.skipped} items were left out: unreadable, or over 10 photos.",
                style = MaterialTheme.typography.bodySmall,
                color = p.attention,
            )
        }
        Text("Nothing is sent until you press Send.", style = MaterialTheme.typography.bodySmall, color = p.inkFaint)
    }
}

@Composable
private fun AgentHeader(agent: Agent) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Portrait(agent.name, agent.hue, Activity.IDLE, 28.dp)
        Spacer(Modifier.width(10.dp))
        Text(agent.name, style = MaterialTheme.typography.titleMedium, color = Slop.palette.ink)
    }
}

@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = Slop.space.accent, modifier = modifier)
}

@Composable
private fun TargetRow(
    title: String,
    subtitle: String?,
    leading: (@Composable () -> Unit)?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val p = Slop.palette
    Row(
        Modifier
            .fillMaxWidth()
            .clip(SlopShapes.agentCard)
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        } else {
            Spacer(Modifier.width(44.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = p.inkFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun NewIcon(shape: androidx.compose.ui.graphics.Shape) {
    Box(Modifier.size(32.dp).clip(shape).background(Slop.space.accentSoft), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Add, contentDescription = null, tint = Slop.space.accent, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun Quiet(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Slop.palette.inkMuted, modifier = Modifier.padding(start = 56.dp, top = 4.dp, bottom = 4.dp))
}
