// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.agents

import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.agents.describe
import com.xblackbytesx.slopbuddy.protocol.agent.AgentJob
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.SessionKey
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class JobsUi(
    val jobs: List<AgentJob> = emptyList(),
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    /** The agent's server has no scheduler. */
    val unavailable: Boolean = false,
    /** Jobs with an action on its way. */
    val busy: Set<String> = emptySet(),
)

/** One line for the agent page: "3 scheduled · next in 6 h", about your own jobs. null: nothing to say. */
fun jobsSummary(ui: JobsUi, now: Instant = Instant.now()): String? {
    if (ui.loading || ui.unavailable || (ui.error != null && ui.jobs.isEmpty())) return null
    val jobs = ui.jobs.filter { !it.builtIn }
    if (jobs.isEmpty()) return "Nothing scheduled yet"
    val active = jobs.count { !it.isPaused && it.state != AgentJob.State.DONE }
    val running = jobs.count { it.isRunning }
    val next = jobs.filter { !it.isPaused }.mapNotNull { parseJobTime(it.nextRunAt) }.minOrNull()
    return buildList {
        add(if (active == jobs.size) "${jobs.size} scheduled" else "$active of ${jobs.size} active")
        if (running > 0) add("$running running")
        else if (next != null) add("next " + nextRunWords(next, now))
    }.joinToString(" · ")
}

/** Loads and acts on an agent's scheduled jobs (decision 34). */
class JobsViewModel(private val graph: AppGraph, private val agentId: String) : ViewModel() {
    private val _ui = MutableStateFlow(JobsUi())
    val ui: StateFlow<JobsUi> = _ui.asStateFlow()

    init { load() }

    fun load(refresh: Boolean = false) {
        viewModelScope.launch {
            if (refresh) _ui.update { it.copy(refreshing = true) }
            try {
                val jobs = graph.hub.client(agentId).jobs()
                _ui.update { it.copy(jobs = jobs ?: it.jobs, loading = false, refreshing = false, error = null, unavailable = jobs == null) }
            } catch (e: Exception) {
                // Keep the last good list; say what failed.
                _ui.update { it.copy(loading = false, refreshing = false, unavailable = false, error = describe(e)) }
            }
        }
    }

    fun pause(job: AgentJob) = act(job) { graph.hub.client(agentId).pauseJob(job.id) }
    fun resume(job: AgentJob) = act(job) { graph.hub.client(agentId).resumeJob(job.id) }

    /** Runs the job now; its state updates once the agent has picked it up. */
    fun runNow(job: AgentJob) = act(job, recheck = true) { graph.hub.client(agentId).runJob(job.id) }

    fun delete(job: AgentJob) = act(job) {
        graph.hub.client(agentId).deleteJob(job.id)
        null
    }

    private fun act(job: AgentJob, recheck: Boolean = false, call: suspend () -> AgentJob?) {
        if (job.id in _ui.value.busy) return
        _ui.update { it.copy(busy = it.busy + job.id, error = null) }
        viewModelScope.launch {
            try {
                val updated = call()
                _ui.update { ui ->
                    ui.copy(jobs = if (updated == null) ui.jobs.filter { it.id != job.id } else ui.jobs.map { if (it.id == job.id) updated else it })
                }
                if (recheck) {
                    delay(2_500)
                    load()
                }
            } catch (e: Exception) {
                _ui.update { it.copy(error = describe(e)) }
            } finally {
                _ui.update { it.copy(busy = it.busy - job.id) }
            }
        }
    }

    /** While a job runs, look again now and then so it settles without a pull. */
    suspend fun followRunning() {
        while (true) {
            delay(10_000)
            if (_ui.value.jobs.any { it.isRunning }) load()
        }
    }
}

/** The agent page's way in: a quiet card above the sessions. */
@Composable
fun ScheduledCard(summary: String, onOpen: () -> Unit) {
    val p = Slop.palette
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(SlopShapes.agentCard)
            .background(p.raised)
            .clickable(onClickLabel = "Open scheduled jobs", onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(34.dp).clip(CircleShape).background(Slop.space.accentSoft), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Schedule, contentDescription = null, tint = Slop.space.accent, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Scheduled", style = MaterialTheme.typography.titleSmall, color = p.ink)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = p.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.inkFaint)
    }
}

@Composable
fun JobsScreen(graph: AppGraph, agentId: String) {
    val agents by graph.hub.agents.collectAsStateWithLifecycle()
    val agent = agents?.firstOrNull { it.id == agentId } ?: return
    val vm: JobsViewModel = viewModel(key = "jobs-$agentId") { JobsViewModel(graph, agentId) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val p = Slop.palette
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    // Only while the screen shows: nothing polls in the background (decision 28).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.followRunning() } }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (!ui.loading) vm.load() }

    Column(Modifier.fillMaxSize()) {
        TopBar(title = "Scheduled")
        PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = { vm.load(refresh = true) }, modifier = Modifier.weight(1f)) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "intro") {
                    Text(
                        "Jobs ${agent.name} runs on its own. To add or change one, ask ${agent.name} in a session.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.inkMuted,
                    )
                }
                ui.error?.let { error ->
                    item(key = "error") { Text(error, style = MaterialTheme.typography.bodyMedium, color = p.attention) }
                }
                when {
                    ui.loading -> item(key = "loading") { Box(Modifier.padding(vertical = 8.dp)) { WorkingDots() } }
                    ui.unavailable -> item(key = "unavailable") {
                        EmptyNote("${agent.name}'s server has no scheduler turned on, so there is nothing to show here.")
                    }
                    ui.jobs.none { !it.builtIn } && ui.error == null -> item(key = "empty") {
                        EmptyNote("Nothing scheduled. Try asking ${agent.name}: “Every weekday at 8, send me the weather.”")
                    }
                }
                val (builtIn, own) = ui.jobs.partition { it.builtIn }
                fun cards(jobs: List<AgentJob>) = items(jobs, key = { it.id }) { job ->
                    JobCard(
                        job = job,
                        busy = job.id in ui.busy,
                        modifier = Modifier.animateItem(),
                        onPauseResume = { if (job.isPaused) vm.resume(job) else vm.pause(job) },
                        onRun = { vm.runNow(job) },
                        onDelete = { deleting = job.id },
                        onOpenResults = job.resultSessionId?.let { id -> { nav.go(SessionKey(agentId, id)) } },
                    )
                }
                cards(own)
                if (builtIn.isNotEmpty()) {
                    item(key = "built-in") {
                        Column(Modifier.padding(top = 12.dp)) {
                            Text("Built in", style = MaterialTheme.typography.titleMedium, color = p.ink)
                            Text(
                                "Housekeeping that comes with the agent's own app. You can pause these, not delete them.",
                                style = MaterialTheme.typography.bodySmall, color = p.inkMuted,
                            )
                        }
                    }
                    cards(builtIn)
                }
            }
        }
    }

    deleting?.let { id ->
        val job = ui.jobs.firstOrNull { it.id == id }
        if (job == null) {
            deleting = null
        } else {
            AlertDialog(
                onDismissRequest = { deleting = null },
                title = { Text("Delete “${jobTitle(job)}”?") },
                text = { Text("${agent.name} stops running it. This can't be undone; pausing keeps it for later.") },
                confirmButton = { TextButton(onClick = { vm.delete(job); deleting = null }) { Text("Delete", color = p.attention) } },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep") } },
            )
        }
    }
}

@Composable
private fun EmptyNote(text: String) {
    Box(Modifier.fillMaxWidth().clip(SlopShapes.agentCard).background(Slop.palette.raised).padding(18.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Slop.palette.inkMuted)
    }
}

@Composable
private fun JobCard(
    job: AgentJob,
    busy: Boolean,
    modifier: Modifier,
    onPauseResume: () -> Unit,
    onRun: () -> Unit,
    onDelete: () -> Unit,
    /** null: its results don't land in a session. */
    onOpenResults: (() -> Unit)?,
) {
    val p = Slop.palette
    val status = job.state
    var open by rememberSaveable(job.id) { mutableStateOf(false) }
    val dim = status == AgentJob.State.PAUSED || status == AgentJob.State.DONE
    Column(
        modifier
            .fillMaxWidth()
            .clip(SlopShapes.agentCard)
            .background(p.raised)
            .clickable(onClickLabel = if (open) "Show less" else "Show the prompt") { open = !open }
            .animateContentSize()
            .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                jobTitle(job),
                style = MaterialTheme.typography.titleMedium,
                color = if (dim) p.inkMuted else p.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            StatusPill(status)
            Spacer(Modifier.width(8.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(jobScheduleWords(job), style = MaterialTheme.typography.bodyMedium, color = p.ink)
        whenLine(job, status)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = p.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        job.allowIn?.let {
            Text(
                "Waiting for your OK. Allow it in $it, under Tasks.",
                style = MaterialTheme.typography.bodySmall, color = p.attention, modifier = Modifier.padding(top = 2.dp, end = 8.dp),
            )
        }
        if ((status == AgentJob.State.FAILED || status == AgentJob.State.DONE) && !job.lastError.isNullOrBlank()) {
            Text(
                job.lastError!!,
                style = MaterialTheme.typography.bodySmall,
                color = p.attention,
                maxLines = if (open) 6 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp, end = 8.dp),
            )
        }
        if (open) {
            job.prompt?.takeIf { it.isNotBlank() }?.let { prompt ->
                Spacer(Modifier.height(10.dp))
                Box(Modifier.padding(end = 8.dp).fillMaxWidth().clip(SlopShapes.code).background(p.surface).padding(12.dp)) {
                    Text(prompt, style = MaterialTheme.typography.bodySmall, color = p.ink, maxLines = 12, overflow = TextOverflow.Ellipsis)
                }
            }
            job.lastResult?.let { result ->
                Spacer(Modifier.height(10.dp))
                Text("Last result", style = MaterialTheme.typography.labelMedium, color = p.inkMuted)
                Text(
                    result, style = MaterialTheme.typography.bodySmall, color = p.ink, maxLines = 8, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp, end = 8.dp),
                )
            }
            // A built-in job tidies up and delivers nothing.
            if (!job.builtIn && (job.deliverTargets.isNotEmpty() || job.lastResult == null)) {
                Spacer(Modifier.height(8.dp))
                Text(deliveryWords(job.deliverTargets), style = MaterialTheme.typography.bodySmall, color = p.inkFaint, modifier = Modifier.padding(end = 8.dp))
            }
            if (onOpenResults != null) TextButton(onClick = onOpenResults) { Text("Open results") }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val terminal = status == AgentJob.State.DONE
            TextButton(onClick = onRun, enabled = !busy && !job.isRunning && !terminal && job.allowIn == null) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Run now")
            }
            if (!terminal) {
                TextButton(onClick = onPauseResume, enabled = !busy && !(job.isPaused && job.allowIn != null)) {
                    Icon(if (job.isPaused) Icons.Rounded.Schedule else Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (job.isPaused) "Resume" else "Pause")
                }
            }
            Spacer(Modifier.weight(1f))
            if (!job.builtIn) {
                IconButton(onClick = onDelete, enabled = !busy) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete job", tint = p.inkMuted)
                }
            }
        }
    }
}

/** "Next in 6 h · last ran 2 h ago" and friends. */
private fun whenLine(job: AgentJob, status: AgentJob.State, now: Instant = Instant.now()): String? {
    val next = parseJobTime(job.nextRunAt)
    val last = parseJobTime(job.lastRunAt)
    val parts = buildList {
        when (status) {
            AgentJob.State.RUNNING -> add("Running now")
            AgentJob.State.PAUSED -> add("Paused")
            AgentJob.State.DONE -> add("Finished its runs")
            else -> if (next != null) add("Next " + nextRunWords(next, now))
        }
        if (last != null) add("last ran " + agoWords(last, now))
        if (job.runsTotal != null && status != AgentJob.State.DONE) add("${job.runsDone} of ${job.runsTotal} runs")
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

private fun agoWords(at: Instant, now: Instant): String {
    val d = Duration.between(at, now)
    return when {
        d.toMinutes() < 1 -> "just now"
        d.toMinutes() < 60 -> "${d.toMinutes()} min ago"
        d.toHours() < 24 -> "${d.toHours()} h ago"
        else -> "${d.toDays()} d ago"
    }
}

@Composable
private fun StatusPill(status: AgentJob.State) {
    val p = Slop.palette
    val (fg, bg) = when (status) {
        AgentJob.State.RUNNING -> Slop.space.onAccent to Slop.space.accent
        AgentJob.State.SCHEDULED -> Slop.space.accent to Slop.space.accentSoft
        AgentJob.State.FAILED -> p.attention to p.attentionSoft
        AgentJob.State.PAUSED, AgentJob.State.DONE -> p.inkMuted to p.surface
    }
    Box(
        Modifier
            .clip(SlopShapes.pill)
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        Text(status.label, style = MaterialTheme.typography.labelMedium, color = fg)
    }
}
