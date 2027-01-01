// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.agents

import android.net.Uri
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.agents.Activity
import com.xblackbytesx.slopbuddy.agents.LiveTurn
import com.xblackbytesx.slopbuddy.agents.Phase
import com.xblackbytesx.slopbuddy.agents.TranscriptItem
import com.xblackbytesx.slopbuddy.agents.abilities
import com.xblackbytesx.slopbuddy.data.Agent
import com.xblackbytesx.slopbuddy.notify.NotifyRules
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalRequest
import com.xblackbytesx.slopbuddy.ui.common.BoxAction
import com.xblackbytesx.slopbuddy.ui.common.BoxLook
import com.xblackbytesx.slopbuddy.ui.common.FillOnce
import com.xblackbytesx.slopbuddy.ui.common.FollowBottom
import com.xblackbytesx.slopbuddy.ui.common.MessageBox
import com.xblackbytesx.slopbuddy.ui.common.PhotoStrip
import com.xblackbytesx.slopbuddy.ui.common.Portrait
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.common.rememberNotificationAsk
import com.xblackbytesx.slopbuddy.ui.markdown.CodeBox
import com.xblackbytesx.slopbuddy.ui.markdown.LinkConfirm
import com.xblackbytesx.slopbuddy.ui.markdown.LinkHandler
import com.xblackbytesx.slopbuddy.ui.markdown.LocalLinkHandler
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes

@Composable
fun SessionScreen(graph: AppGraph, agentId: String, sessionId: String?, draftId: String? = null) {
    val agents by graph.hub.agents.collectAsStateWithLifecycle()
    val agent = agents?.firstOrNull { it.id == agentId } ?: return
    val vm: SessionViewModel = viewModel(key = "$agentId/${sessionId ?: "new"}") { SessionViewModel(graph, agentId, sessionId, draftId) }
    val photos by vm.photos.collectAsStateWithLifecycle()
    val preparing by vm.preparing.collectAsStateWithLifecycle()
    val draftText by vm.draftText.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val shownSession by vm.session.collectAsStateWithLifecycle()
    var linkToConfirm by remember { mutableStateOf<String?>(null) }
    val askNotifications = rememberNotificationAsk(graph.prefs)
    var sent by rememberSaveable { mutableIntStateOf(0) }
    val models by vm.models.collectAsStateWithLifecycle()
    var pickingModel by rememberSaveable { mutableStateOf(false) }
    // Back from elsewhere: fetch what changed, keeping what is shown if that fails (decision 31).
    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.refreshIfStale() }
    var dismissedApproval by rememberSaveable { mutableStateOf<String?>(null) }

    val approval = live?.approval
    val approvalKey = live?.let(NotifyRules::approvalKey)

    CompositionLocalProvider(LocalLinkHandler provides LinkHandler { linkToConfirm = it }) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
            val liveTitle = live?.let { l -> l.yourText.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: if (l.yourPhotos.isNotEmpty()) "Photo" else null }
            TopBar(title = ui.title ?: liveTitle ?: if (shownSession == null) "New session" else null) {
                Portrait(agent.name, agent.hue, if (live?.phase == Phase.NEEDS_YOU) Activity.NEEDS_YOU else if (live?.isActive == true) Activity.WORKING else Activity.IDLE, 28.dp, Modifier.padding(end = 12.dp))
            }
            SessionModelChip(
                picked = ui.model,
                default = models.default,
                // A run in progress keeps its model; the choice applies from the next message.
                enabled = live?.isActive != true,
                onClick = { pickingModel = true },
            )
            Transcript(
                agent = agent,
                items = ui.items,
                live = live,
                sending = ui.sending,
                sendingPhotos = ui.sendingPhotos,
                empty = shownSession == null && live == null && ui.sending == null,
                loading = ui.loading,
                error = ui.error,
                onRetry = vm::reload,
                sentCount = sent,
                onReview = { dismissedApproval = null },
                modifier = Modifier.weight(1f),
            )
            if (ui.error != null && (ui.items.isNotEmpty() || live != null)) {
                Text(ui.error!!, color = Slop.palette.attention, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            }
            Composer(
                running = live?.isActive == true && live?.runId != null,
                settingUp = ui.sending != null || (live?.isActive == true && live?.runId == null),
                onSend = { askNotifications(); sent++; vm.send(it) },
                onStop = vm::stop,
                canSteer = agent.abilities.steer,
                agentName = agent.name,
                photos = photos.map { it.path },
                preparing = preparing,
                onAddPhotos = vm::addPhotos,
                onRemovePhoto = { i -> photos.getOrNull(i)?.let(vm::removePhoto) },
                draftText = draftText,
                onDraftShown = vm::draftShown,
            )
        }
    }

    if (approval != null && approvalKey != null && dismissedApproval != approvalKey) {
        ApprovalSheet(
            agent = agent,
            request = approval,
            problem = ui.error,
            onAnswer = { vm.answer(approval, it) },
            onDismiss = { dismissedApproval = approvalKey },
        )
    }
    if (pickingModel) {
        AgentModelPicker(
            agentName = agent.name,
            models = models,
            picked = ui.model,
            onRetry = { vm.loadModels(refresh = true) },
            onPick = { vm.pickModel(it); pickingModel = false },
            onDismiss = { pickingModel = false },
        )
    }
    linkToConfirm?.let { url -> LinkConfirm(url) { linkToConfirm = null } }
}

@Composable
private fun Transcript(
    agent: Agent,
    items: List<TranscriptItem>,
    live: LiveTurn?,
    sending: String?,
    sendingPhotos: List<String>,
    empty: Boolean,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    sentCount: Int,
    onReview: () -> Unit,
    modifier: Modifier,
) {
    if (empty) {
        Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Portrait(agent.name, agent.hue, Activity.IDLE, 64.dp)
                Spacer(Modifier.height(16.dp))
                Text("What should ${agent.name} do?", style = MaterialTheme.typography.titleLarge, color = Slop.palette.ink)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Describe the task. It keeps working if you leave, and asks before anything risky.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Slop.palette.inkMuted,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }
    val saved = visibleSaved(items, live)
    if (saved.isEmpty() && live == null && sending == null) {
        // Never a blank page: say that it is loading, or why it isn't there.
        Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            if (error != null && !loading) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error, style = MaterialTheme.typography.bodyLarge, color = Slop.palette.inkMuted, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = onRetry) { Text("Try again") }
                }
            } else {
                WorkingDots()
            }
        }
        return
    }
    // Newest at the bottom, anchored there while a reply grows (reverse layout).
    val state = rememberLazyListState()
    val bottomKey = when {
        live != null -> "live-turn"
        sending != null -> "live-you"
        else -> saved.lastOrNull()?.key
    }
    FollowBottom(state, bottomKey, sentCount)
    LazyColumn(
        modifier.fillMaxSize(),
        state = state,
        reverseLayout = true,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.Bottom),
    ) {
        if (live != null) {
            val activity = if (live.phase == Phase.NEEDS_YOU) Activity.NEEDS_YOU else if (live.isActive) Activity.WORKING else Activity.IDLE
            item(key = "live-turn") {
                Column(Modifier.animateItem(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AgentTurn(agent, live.parts, activity = activity)
                    LiveFooter(live, onReview)
                }
            }
            item(key = "live-you") { YourTurn(live.yourText, Modifier.animateItem(), photos = live.yourPhotos, photoCount = live.savedPhotos) }
        } else if (sending != null) {
            item(key = "live-you") { YourTurn(sending, Modifier.animateItem(), pending = true, photos = sendingPhotos) }
        }
        items(saved.asReversed(), key = { it.key }) { item ->
            when (item) {
                is TranscriptItem.You -> YourTurn(item.text, Modifier.animateItem(), photoCount = item.photos)
                is TranscriptItem.Agent -> AgentTurn(agent, item.parts, Modifier.animateItem())
            }
        }
    }
}

@Composable
private fun Composer(
    running: Boolean,
    settingUp: Boolean,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    /** Whether words can be added while it works; if not, the box keeps them until it is done. */
    canSteer: Boolean,
    agentName: String,
    photos: List<String>,
    preparing: Int,
    onAddPhotos: (List<Uri>) -> Unit,
    onRemovePhoto: (Int) -> Unit,
    draftText: String?,
    onDraftShown: () -> Unit,
) {
    val p = Slop.palette
    val field = rememberTextFieldState()
    FillOnce(field, draftText, onDraftShown)
    // Photos go with a new message, all of them; while the agent works, only words can be added.
    val canSend = !settingUp && preparing == 0 && (field.text.isNotBlank() || photos.isNotEmpty())
    Column(Modifier.fillMaxWidth()) {
        PhotoStrip(photos, preparing, onRemovePhoto, Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
        MessageBox(
            field = field,
            hint = if (!running) "Message $agentName" else if (canSteer) "Add to what $agentName is doing" else "$agentName is working",
            action = when {
                running -> if (canSteer && field.text.isNotBlank()) BoxAction.STEER else BoxAction.STOP
                canSend -> BoxAction.SEND
                else -> BoxAction.NONE
            },
            onAction = { action ->
                if (action == BoxAction.STOP) onStop() else {
                    onSend(field.text.toString())
                    field.clearText()
                }
            },
            look = BoxLook(SlopShapes.agentInput, SlopShapes.portrait, idle = p.sunken, stop = p.attentionSoft, onStop = p.attention),
            photoCount = photos.size + preparing,
            canAttach = !running,
            onAddPhotos = onAddPhotos,
        )
    }
}

/**
 * Asks before the agent goes on (decision 19). "Allow once" is the easy
 * choice; "Always" needs a second, explicit confirmation because it changes
 * the agent's rules for good, and SlopBuddy cannot undo it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ApprovalSheet(
    agent: Agent,
    request: ApprovalRequest,
    /** Why the last answer didn't get through. */
    problem: String?,
    onAnswer: (ApprovalChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = Slop.palette
    val haptics = LocalHapticFeedback.current
    // Fully open at once: every choice visible, nothing half-hidden below the fold.
    @Suppress("DEPRECATION")
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmAlways by remember { mutableStateOf(false) }
    LaunchedEffect(request) { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
    fun answer(c: ApprovalChoice) {
        haptics.performHapticFeedback(if (c == ApprovalChoice.DENY) HapticFeedbackType.Reject else HapticFeedbackType.Confirm)
        onAnswer(c)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, shape = SlopShapes.sheet, containerColor = p.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Portrait(agent.name, agent.hue, Activity.NEEDS_YOU, 40.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("${agent.name} asks first", style = MaterialTheme.typography.titleLarge, color = p.ink)
                    Text(if (request.answerIn == null) "Nothing happens until you choose." else "Nothing happens until it's answered.", style = MaterialTheme.typography.bodySmall, color = p.inkMuted)
                }
            }
            // However long the command is, all of it can be read and every answer stays on screen.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                request.description?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyLarge, color = p.ink)
                }
                request.command?.takeIf { it.isNotBlank() }?.let { CodeBox(it, "command", wrap = true) }
            }
            if (problem != null) Text(problem, style = MaterialTheme.typography.bodySmall, color = p.attention)
            val choices = request.choices
            request.answerIn?.let {
                Text(
                    "Answer this in $it. ${agent.name} is connected with a token, and a token can't say yes or no.",
                    style = MaterialTheme.typography.bodyMedium, color = p.ink,
                )
            }
            // A yes that reaches further than this one action says so, and is never the big button (decision 43).
            if (ApprovalChoice.TASK in choices) {
                FilledTonalButton(
                    onClick = { answer(ApprovalChoice.TASK) },
                    shape = SlopShapes.agentInput,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = Slop.space.accentSoft, contentColor = p.ink),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Allow for this task") }
                Text(
                    "This action, and everything else it needs to finish this task, without asking again.",
                    style = MaterialTheme.typography.bodySmall, color = p.inkMuted,
                )
            }
            if (ApprovalChoice.ONCE in choices) {
                Button(
                    onClick = { answer(ApprovalChoice.ONCE) },
                    shape = SlopShapes.agentInput,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Allow once") }
            }
            if (ApprovalChoice.SESSION in choices) {
                FilledTonalButton(
                    onClick = { answer(ApprovalChoice.SESSION) },
                    shape = SlopShapes.agentInput,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = Slop.space.accentSoft, contentColor = p.ink),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Allow for this session") }
            }
            if (ApprovalChoice.DENY in choices) {
                OutlinedButton(
                    onClick = { answer(ApprovalChoice.DENY) },
                    shape = SlopShapes.agentInput,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = p.attention),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Don't allow") }
            }
            if (ApprovalChoice.ALWAYS in choices) {
                TextButton(onClick = { confirmAlways = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("Always allow this", color = p.inkMuted)
                }
            }
        }
    }
    if (confirmAlways) {
        AlertDialog(
            onDismissRequest = { confirmAlways = false },
            title = { Text("Always allow?") },
            text = { Text("${agent.name} won't ask again before commands like this one, in any session. Only its own settings can undo this.") },
            confirmButton = { TextButton(onClick = { confirmAlways = false; answer(ApprovalChoice.ALWAYS) }) { Text("Always allow", color = p.attention) } },
            dismissButton = { TextButton(onClick = { confirmAlways = false }) { Text("Cancel") } },
        )
    }
}

/**
 * While a run is live, Hermes may already have saved its start. Everything
 * from the saved copy of your message on is shown by the live turn instead,
 * so nothing appears twice.
 */
internal fun visibleSaved(items: List<TranscriptItem>, live: LiveTurn?): List<TranscriptItem> {
    if (live == null) return items
    // A photo with no words: Hermes saves it with words of its own, so match on the photo.
    val photoOnly = live.yourText.isBlank() && live.yourPhotos.isNotEmpty()
    val cut = items.indexOfLast { it is TranscriptItem.You && (it.text.trim() == live.yourText.trim() || (photoOnly && it.photos > 0)) }
    return if (cut >= 0 && items.subList(cut, items.size).none { it is TranscriptItem.You && it !== items[cut] }) items.subList(0, cut) else items
}
