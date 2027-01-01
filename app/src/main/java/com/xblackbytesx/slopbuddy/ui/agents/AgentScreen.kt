// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.agents

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.agents.Activity
import com.xblackbytesx.slopbuddy.agents.LiveTurn
import com.xblackbytesx.slopbuddy.agents.Phase
import com.xblackbytesx.slopbuddy.agents.abilities
import com.xblackbytesx.slopbuddy.agents.describe
import com.xblackbytesx.slopbuddy.data.Agent
import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.agent.AgentSession
import com.xblackbytesx.slopbuddy.ui.JobsKey
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.ReconnectKey
import com.xblackbytesx.slopbuddy.ui.SessionKey
import com.xblackbytesx.slopbuddy.ui.common.Portrait
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.common.relativeTime
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SessionsUi(
    val sessions: List<AgentSession> = emptyList(),
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null,
    /** The sign-in ended (decision 43): the page offers to sign in again instead of an error. */
    val signedOut: Boolean = false,
)

class AgentViewModel(private val graph: AppGraph, val agentId: String) : ViewModel() {
    private val _ui = MutableStateFlow(SessionsUi())
    val ui: StateFlow<SessionsUi> = _ui.asStateFlow()

    /** Sessions the server has handed out so far, hidden ones included: where the next page starts. */
    private var fetched = 0
    private var loading: Job? = null
    val live: StateFlow<Map<String, LiveTurn>> =
        graph.hub.liveSessions(agentId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    val activity: StateFlow<Activity> =
        graph.hub.activity(agentId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Activity.IDLE)

    init {
        load(refresh = false)
        // Signed in again or connected another way: start over with the new connection.
        viewModelScope.launch {
            graph.hub.agents.map { list -> list?.firstOrNull { it.id == agentId }?.sealedKey }.filterNotNull()
                .distinctUntilChanged().drop(1).collect { load(refresh = true, quiet = true) }
        }
        // A finished run changes titles and order: refresh quietly.
        viewModelScope.launch {
            graph.hub.runFinished.collect { if (it.agentId == agentId) load(refresh = true, quiet = true) }
        }
    }

    fun load(refresh: Boolean, quiet: Boolean = false) {
        // The newest request wins, so an older page never lands in a newer list.
        loading?.cancel()
        loading = viewModelScope.launch {
            if (refresh && !quiet) _ui.update { it.copy(refreshing = true) }
            try {
                val page = graph.hub.client(agentId).sessions(limit = PAGE)
                fetched = page.sessions.count { !it.pinned }
                _ui.value = SessionsUi(sessions = page.sessions.visible(), loading = false, hasMore = page.hasMore)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Keep the last good list; say what failed.
                _ui.update { it.copy(loading = false, refreshing = false, error = describe(e), signedOut = e is WireError.SignedOut) }
            }
        }
    }

    fun loadMore() {
        if (!_ui.value.hasMore || loading?.isActive == true) return
        loading = viewModelScope.launch {
            try {
                // A page can hold only hidden sessions: go on until something shows or the list ends.
                do {
                    val page = graph.hub.client(agentId).sessions(limit = PAGE, offset = fetched)
                    fetched += page.sessions.count { !it.pinned }
                    val before = _ui.value.sessions
                    val now = (before + page.sessions.visible()).distinctBy { it.id }
                    _ui.update { it.copy(sessions = now, hasMore = page.hasMore && page.sessions.any { s -> !s.pinned }) }
                } while (_ui.value.hasMore && now.size == before.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(error = describe(e)) }
            }
        }
    }

    fun rename(id: String, title: String) = edit(id) { graph.hub.client(agentId).updateSession(id, title = title) }
    fun setPinned(id: String, pinned: Boolean) = edit(id) { graph.hub.client(agentId).updateSession(id, pinned = pinned) }
    fun archive(id: String) = edit(id, remove = true) { graph.hub.client(agentId).updateSession(id, archived = true) }
    fun delete(id: String) = edit(id, remove = true) { graph.hub.client(agentId).deleteSession(id); null }

    private fun edit(id: String, remove: Boolean = false, call: suspend () -> AgentSession?) {
        viewModelScope.launch {
            try {
                val updated = call()
                _ui.update { ui ->
                    val list = if (remove) ui.sessions.filterNot { it.id == id }
                    else ui.sessions.map { if (it.id == id && updated != null) updated else it }
                    ui.copy(sessions = list.sortedByDescending { it.pinned }, error = null)
                }
            } catch (e: Exception) {
                _ui.update { it.copy(error = describe(e)) }
            }
        }
    }

    private fun List<AgentSession>.visible() = filterNot { it.hidden }

    private companion object {
        const val PAGE = 50
    }
}

@Composable
fun AgentScreen(graph: AppGraph, agentId: String) {
    val agents by graph.hub.agents.collectAsStateWithLifecycle()
    val agent = agents?.firstOrNull { it.id == agentId } ?: return
    val vm: AgentViewModel = viewModel(key = agentId) { AgentViewModel(graph, agentId) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val activity by vm.activity.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val jobsVm: JobsViewModel = viewModel(key = "jobs-$agentId") { JobsViewModel(graph, agentId) }
    val jobs by jobsVm.ui.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (!jobs.loading) jobsVm.load() }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title = null)
            PullToRefreshBox(
                isRefreshing = ui.refreshing,
                onRefresh = { vm.load(refresh = true) },
                modifier = Modifier.weight(1f),
            ) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 120.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    item(key = "header") { AgentHeader(agent, activity) }
                    item(key = "connection") { ConnectionRow(agent, ui.signedOut) { nav.go(ReconnectKey(agentId)) } }
                    jobsSummary(jobs)?.let { summary ->
                        item(key = "scheduled") { ScheduledCard(summary) { nav.go(JobsKey(agentId)) } }
                    }
                    if (ui.error != null && !ui.signedOut) {
                        item(key = "error") {
                            Text(ui.error!!, color = Slop.palette.attention, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
                        }
                    }
                    if (!ui.loading && ui.sessions.isEmpty() && ui.error == null) {
                        item(key = "empty") {
                            Text(
                                "No sessions yet. Start one and tell ${agent.name} what you need.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Slop.palette.inkMuted,
                                modifier = Modifier.padding(vertical = 16.dp),
                            )
                        }
                    }
                    items(ui.sessions, key = { it.id }) { s ->
                        SessionRow(
                            session = s,
                            live = live[s.id],
                            modifier = Modifier.animateItem(),
                            onOpen = { nav.go(SessionKey(agentId, s.id)) },
                            onRename = { vm.rename(s.id, it) },
                            onPin = { vm.setPinned(s.id, !s.pinned) },
                            onArchive = { vm.archive(s.id) },
                            onDelete = { vm.delete(s.id) },
                        )
                    }
                    if (ui.hasMore) {
                        item(key = "more") {
                            LaunchedEffect(ui.sessions.size) { vm.loadMore() }
                        }
                    }
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { nav.go(SessionKey(agentId, null)) },
            shape = SlopShapes.agentInput,
            containerColor = Slop.space.accent,
            contentColor = Slop.space.onAccent,
            modifier = Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.navigationBars).padding(20.dp),
        ) {
            Icon(Icons.Rounded.Edit, contentDescription = null)
            Spacer(Modifier.width(10.dp))
            Text("New session")
        }
    }
}

@Composable
private fun AgentHeader(agent: Agent, activity: Activity) {
    val p = Slop.palette
    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Portrait(agent.name, agent.hue, activity, 72.dp, Modifier.sharedPortrait(agent.id))
        Spacer(Modifier.width(16.dp))
        Column {
            Text(agent.name, style = MaterialTheme.typography.headlineMedium, color = p.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(hostOf(agent), style = MaterialTheme.typography.bodySmall, color = p.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** How the agent is connected, when that says something about what it can do or how long it lasts (decision 43). */
@Composable
private fun ConnectionRow(agent: Agent, signedOut: Boolean, onChange: () -> Unit) {
    val p = Slop.palette
    val signIn = agent.signIn
    if (signIn == null && !agent.abilities.limited) return
    val ended = signIn != null && (signedOut || signIn.until <= System.currentTimeMillis())
    Row(
        Modifier.fillMaxWidth().padding(bottom = 16.dp).clip(SlopShapes.agentCard)
            .background(if (ended) p.attentionSoft else p.raised).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            when {
                ended -> "You're signed out. Sign-ins last a week."
                signIn != null -> "Signed in as ${signIn.username} until ${SIGN_IN_DAY.format(Instant.ofEpochMilli(signIn.until).atZone(ZoneId.systemDefault()))}"
                else -> "Limited: connected with a token. Approvals, scheduled tasks, mail, calendar and files need a sign-in."
            },
            style = MaterialTheme.typography.bodyMedium, color = if (ended) p.ink else p.inkMuted, modifier = Modifier.weight(1f).padding(vertical = 6.dp),
        )
        TextButton(onClick = onChange) { Text(if (ended) "Sign in again" else "Change", color = if (ended) p.attention else Slop.space.accent) }
    }
}

private val SIGN_IN_DAY = DateTimeFormatter.ofPattern("MMMM d", Locale.US)

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun SessionRow(
    session: AgentSession,
    live: LiveTurn?,
    modifier: Modifier,
    onOpen: () -> Unit,
    onRename: (String) -> Unit,
    onPin: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
) {
    val p = Slop.palette
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val title = session.title?.takeIf { it.isNotBlank() } ?: session.preview?.takeIf { it.isNotBlank() } ?: "Untitled session"

    Box(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(SlopShapes.agentCard)
                .combinedClickable(
                    onClick = onOpen,
                    onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
                    onLongClickLabel = "Session options",
                )
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                val sub = buildList {
                    add(relativeTime(session.lastActive))
                    session.via?.let { add("via $it") }
                }.filter { it.isNotBlank() }.joinToString(" · ")
                Text(sub, style = MaterialTheme.typography.bodySmall, color = p.inkFaint, maxLines = 1)
            }
            when {
                live?.phase == Phase.NEEDS_YOU -> StatusDot(p.attention)
                live != null -> StatusDot(Slop.space.accent)
                session.pinned -> Icon(Icons.Rounded.PushPin, contentDescription = "Pinned", tint = p.inkFaint, modifier = Modifier.size(16.dp))
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
            DropdownMenuItem(text = { Text(if (session.pinned) "Unpin" else "Pin") }, onClick = { menu = false; onPin() })
            DropdownMenuItem(text = { Text("Archive") }, onClick = { menu = false; onArchive() })
            DropdownMenuItem(text = { Text("Delete", color = p.attention) }, onClick = { menu = false; deleting = true })
        }
    }
    if (renaming) {
        val field = rememberTextFieldState(session.title.orEmpty())
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename session") },
            text = { OutlinedTextField(state = field, shape = SlopShapes.agentInput) },
            confirmButton = { TextButton(onClick = { renaming = false; onRename(field.text.toString().trim()) }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete this session?") },
            text = { Text("It's removed from the agent's server, with everything said in it. Archive keeps it out of sight instead.") },
            confirmButton = { TextButton(onClick = { deleting = false; onDelete() }) { Text("Delete", color = p.attention) } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun StatusDot(color: Color) {
    Box(Modifier.size(10.dp).background(color, CircleShape))
}
