// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.agents

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SubdirectoryArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.agents.Activity
import com.xblackbytesx.slopbuddy.agents.LiveTurn
import com.xblackbytesx.slopbuddy.agents.Phase
import com.xblackbytesx.slopbuddy.agents.TranscriptItem
import com.xblackbytesx.slopbuddy.data.Agent
import com.xblackbytesx.slopbuddy.protocol.hermes.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.hermes.ApprovalRequest
import com.xblackbytesx.slopbuddy.protocol.hermes.RunImage
import com.xblackbytesx.slopbuddy.ui.common.PhotoStrip
import com.xblackbytesx.slopbuddy.ui.common.Portrait
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.common.FollowBottom
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.runtime.mutableIntStateOf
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
    val approvalKey = approval?.let { it.requestId ?: "${live?.runId}:${live?.lastSeq}" }
    val sheetOpen = approval != null && dismissedApproval != approvalKey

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
                onSend = { askNotifications(); sent++; vm.send(it) },
                onStop = vm::stop,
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

    if (sheetOpen) {
        ApprovalSheet(
            agent = agent,
            request = approval,
            onAnswer = { vm.answer(it) },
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
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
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
                    Text(error, style = MaterialTheme.typography.bodyLarge, color = Slop.palette.inkMuted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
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
            item(key = "live-you") { YourTurn(live.yourText, Modifier.animateItem(), photos = live.yourPhotos) }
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
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    agentName: String,
    photos: List<String>,
    preparing: Int,
    onAddPhotos: (List<Uri>) -> Unit,
    onRemovePhoto: (Int) -> Unit,
    draftText: String?,
    onDraftShown: () -> Unit,
) {
    val p = Slop.palette
    val haptics = LocalHapticFeedback.current
    val field = rememberTextFieldState()
    // A share's text arrives once (decision 36); it is yours to edit before sending.
    LaunchedEffect(draftText) {
        if (draftText != null) {
            field.setTextAndPlaceCursorAtEnd(draftText)
            onDraftShown()
        }
    }
    // Android's photo picker: no permission, and only the photos you choose reach the app (decision 37).
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(RunImage.MAX_PER_MESSAGE)) { uris ->
        if (uris.isNotEmpty()) onAddPhotos(uris)
    }
    // Photos go with a new message; while the agent works, only words can be added.
    val hasText = field.text.isNotBlank() || (!running && photos.isNotEmpty() && preparing == 0)
    Column(Modifier.fillMaxWidth()) {
        PhotoStrip(photos, preparing, onRemovePhoto, Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 12.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            IconButton(
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                enabled = !running && photos.size + preparing < RunImage.MAX_PER_MESSAGE,
                modifier = Modifier.size(52.dp),
            ) {
                Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = "Add photos", tint = if (running) p.inkFaint else p.inkMuted)
            }
            Spacer(Modifier.width(4.dp))
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp)
                    .clip(SlopShapes.agentInput)
                    .background(p.raised)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (field.text.isEmpty()) {
                    Text(
                        if (running) "Add to what $agentName is doing" else "Message $agentName",
                        style = MaterialTheme.typography.bodyLarge,
                        color = p.inkFaint,
                    )
                }
                BasicTextField(
                    state = field,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = p.ink),
                    cursorBrush = SolidColor(Slop.space.accent),
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.width(8.dp))
            // One button that changes meaning: send, add to the running task, or stop.
            val mode = when {
                hasText && running -> "steer"
                hasText -> "send"
                running -> "stop"
                else -> "idle"
            }
            AnimatedContent(
                mode,
                transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.8f)) togetherWith (fadeOut() + scaleOut(targetScale = 0.8f)) },
                label = "composerAction",
            ) { m ->
                val stop = m == "stop"
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        if (stop) onStop() else {
                            onSend(field.text.toString())
                            field.clearText()
                        }
                    },
                    enabled = m != "idle",
                    modifier = Modifier
                        .size(52.dp)
                        .clip(SlopShapes.portrait)
                        .background(
                            when (m) {
                                "idle" -> p.sunken
                                "stop" -> p.attentionSoft
                                else -> Slop.space.accent
                            },
                        ),
                ) {
                    Icon(
                        when (m) {
                            "stop" -> Icons.Rounded.Stop
                            "steer" -> Icons.Rounded.SubdirectoryArrowRight
                            else -> Icons.AutoMirrored.Rounded.Send
                        },
                        contentDescription = when (m) {
                            "stop" -> "Stop"
                            "steer" -> "Add to the running task"
                            else -> "Send"
                        },
                        tint = when (m) {
                            "idle" -> p.inkFaint
                            "stop" -> p.attention
                            else -> Slop.space.onAccent
                        },
                    )
                }
            }
        }
    }
}

/**
 * Asks before the agent goes on (decision 19). "Allow once" is the easy
 * choice; "Always" needs a second, explicit confirmation because it changes
 * the agent's rules for good, and SlopBuddy cannot undo it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ApprovalSheet(agent: Agent, request: ApprovalRequest, onAnswer: (ApprovalChoice) -> Unit, onDismiss: () -> Unit) {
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
                    Text("Nothing happens until you choose.", style = MaterialTheme.typography.bodySmall, color = p.inkMuted)
                }
            }
            request.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge, color = p.ink)
            }
            request.command?.takeIf { it.isNotBlank() }?.let { CodeBox(it, "command") }
            val choices = request.choices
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
