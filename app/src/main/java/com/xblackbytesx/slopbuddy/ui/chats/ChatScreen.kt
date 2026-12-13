// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.chats

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextAlign
import com.xblackbytesx.slopbuddy.data.chat.PhotoRow
import com.xblackbytesx.slopbuddy.data.chat.PhotoWindow
import com.xblackbytesx.slopbuddy.protocol.hermes.RunImage
import com.xblackbytesx.slopbuddy.ui.common.PhotoStrip
import com.xblackbytesx.slopbuddy.ui.common.PhotoThumb
import android.content.ClipData
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.chats.ModelChoice
import com.xblackbytesx.slopbuddy.chats.Reply
import com.xblackbytesx.slopbuddy.chats.ReplyPhase
import com.xblackbytesx.slopbuddy.data.chat.ChatRow
import com.xblackbytesx.slopbuddy.data.chat.MessageRow
import com.xblackbytesx.slopbuddy.protocol.openai.ChatMessage
import com.xblackbytesx.slopbuddy.ui.agents.ThinkingPart
import com.xblackbytesx.slopbuddy.ui.agents.WorkingDots
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.common.FollowBottom
import androidx.compose.runtime.mutableIntStateOf
import com.xblackbytesx.slopbuddy.ui.common.rememberNotificationAsk
import com.xblackbytesx.slopbuddy.ui.markdown.LinkConfirm
import com.xblackbytesx.slopbuddy.ui.markdown.LinkHandler
import com.xblackbytesx.slopbuddy.ui.markdown.LocalLinkHandler
import com.xblackbytesx.slopbuddy.ui.markdown.Markdown
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import kotlinx.coroutines.launch

/** Above this share of the context window the meter turns to the attention color (decision 25). */
internal const val CONTEXT_WARN = 0.85f

/**
 * One chat (decisions 22-27): your messages in round bubbles, answers as
 * plain text led by the model's circle, reasoning folded, a thin context
 * ring in the top bar.
 */
@Composable
fun ChatScreen(graph: AppGraph, chatId: String?, draftId: String? = null) {
    val vm: ChatViewModel = viewModel(key = "chat/${chatId ?: "new"}") { ChatViewModel(graph, chatId, draftId) }
    val attached by vm.attached.collectAsStateWithLifecycle()
    val preparing by vm.preparing.collectAsStateWithLifecycle()
    val photos by vm.photos.collectAsStateWithLifecycle()
    val problem by vm.problem.collectAsStateWithLifecycle()
    val draftText by vm.draftText.collectAsStateWithLifecycle()
    val chat by vm.chat.collectAsStateWithLifecycle()
    val messages by vm.messages.collectAsStateWithLifecycle()
    val reply by vm.reply.collectAsStateWithLifecycle()
    val pending by vm.pending.collectAsStateWithLifecycle()
    val id by vm.id.collectAsStateWithLifecycle()
    var picking by rememberSaveable { mutableStateOf(false) }
    var linkToConfirm by remember { mutableStateOf<String?>(null) }
    val askNotifications = rememberNotificationAsk(graph.prefs)
    var sent by rememberSaveable { mutableIntStateOf(0) }
    var editing by rememberSaveable { mutableStateOf(false) }
    val field = rememberTextFieldState()
    // A share's text arrives once (decision 36), into the box, to edit before sending.
    LaunchedEffect(draftText) {
        draftText?.let {
            field.setTextAndPlaceCursorAtEnd(it)
            vm.draftShown()
        }
    }

    val current: ModelChoice? = chat?.let { ModelChoice(it.serverId, it.model, it.modelTitle, it.contextLength) } ?: pending
    val modelName = current?.let { displayName(it.model, it.title) }
    val list = messages
    val live = reply?.takeIf { list != null && showLive(it, list) }
    val writing = reply?.isWriting == true
    val share = chat?.let { contextShare(it) }

    // A new chat without a model to start with: offer the picker right away.
    LaunchedEffect(chatId) { if (chatId == null && pending == null) picking = true }

    CompositionLocalProvider(LocalLinkHandler provides LinkHandler { linkToConfirm = it }) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
            TopBar(title = chat?.title ?: if (id == null) "New chat" else null) {
                if (share != null) ContextRing(share, chat!!, Modifier.padding(end = 14.dp))
            }
            ModelChip(modelName, enabled = !writing, onClick = { picking = true })
            if (list == null) {
                Spacer(Modifier.weight(1f))
            } else {
                Conversation(
                    messages = list,
                    photos = photos,
                    photoPath = { graph.chats.fileOf(it).path },
                    onSendAgain = vm::sendAgain,
                    live = live,
                    modelName = modelName ?: "",
                    currentModel = current?.model,
                    writing = writing,
                    sentCount = sent,
                    onRegenerate = vm::regenerate,
                    onEdit = { text ->
                        editing = true
                        field.setTextAndPlaceCursorAtEnd(text)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
            if (share != null && share >= CONTEXT_WARN) {
                Text(
                    "This chat fills ${(share * 100).toInt().coerceAtMost(100)}% of what $modelName can read at once. " +
                        "Older messages may be forgotten; a new chat starts fresh.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Slop.palette.attention,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                )
            }
            Composer(
                field = field,
                writing = writing,
                editing = editing,
                enabled = current != null,
                modelName = modelName,
                photos = attached.map { it.path },
                preparing = preparing,
                problem = problem,
                onAddPhotos = { vm.problemShown(); vm.addPhotos(it) },
                onRemovePhoto = { i -> attached.getOrNull(i)?.let(vm::removePhoto) },
                onSend = { text ->
                    askNotifications()
                    sent++
                    if (editing) {
                        editing = false
                        vm.editLast(text)
                    } else {
                        vm.send(text)
                    }
                },
                onStop = vm::stop,
                onCancelEdit = {
                    editing = false
                    field.clearText()
                },
            )
        }
    }

    if (picking) {
        ModelPicker(graph, current, onPick = { vm.pick(it); picking = false }, onDismiss = { picking = false })
    }
    linkToConfirm?.let { url -> LinkConfirm(url) { linkToConfirm = null } }
}

/** How full the model's window was at the last answer; null when the server didn't say. */
internal fun contextShare(chat: ChatRow): Float? {
    val used = chat.usedTokens ?: return null
    val window = chat.contextLength?.takeIf { it > 0 } ?: return null
    return used.toFloat() / window
}

@Composable
private fun ContextRing(share: Float, chat: ChatRow, modifier: Modifier = Modifier) {
    val p = Slop.palette
    val color = if (share >= CONTEXT_WARN) p.attention else Slop.space.accent
    val track = p.inkFaint.copy(alpha = 0.25f)
    val label = "${shortTokens(chat.usedTokens ?: 0)} of ${shortTokens(chat.contextLength ?: 0)} context used"
    Canvas(modifier.size(22.dp).semantics { contentDescription = label }) {
        val stroke = 3.dp.toPx()
        val inset = stroke / 2
        val arcSize = Size(size.width - stroke, size.height - stroke)
        drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
        drawArc(color, -90f, 360f * share.coerceIn(0.02f, 1f), false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}

@Composable
private fun ModelChip(name: String?, enabled: Boolean, onClick: () -> Unit) {
    val p = Slop.palette
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), horizontalArrangement = Arrangement.Center) {
        Row(
            Modifier
                .clip(SlopShapes.pill)
                .background(p.raised)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(start = 6.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (name != null) {
                ModelPortrait(name, 22.dp)
                Spacer(Modifier.width(8.dp))
            } else {
                Spacer(Modifier.width(6.dp))
            }
            Text(name ?: "Pick a model", style = MaterialTheme.typography.labelLarge, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Rounded.ExpandMore, contentDescription = "Change model", tint = p.inkMuted, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun Conversation(
    messages: List<MessageRow>,
    photos: Map<Long, List<PhotoRow>>,
    photoPath: (PhotoRow) -> String,
    onSendAgain: (PhotoRow) -> Unit,
    live: Reply?,
    modelName: String,
    currentModel: String?,
    writing: Boolean,
    sentCount: Int,
    onRegenerate: () -> Unit,
    onEdit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = rememberLazyListState()
    val lastYours = messages.lastOrNull { it.role == ChatMessage.USER }?.id
    val lastAnswer = messages.lastOrNull()?.takeIf { it.role == ChatMessage.ASSISTANT }?.id
    // Decision 38: the same rule decides what is sent and what is labeled as no longer sent.
    val sent = PhotoWindow.attached(messages)
    val newestDropped = messages.lastOrNull { it.id !in sent && photos[it.id].orEmpty().isNotEmpty() }?.id
    // Newest at the bottom, anchored there while an answer grows (reverse layout, decision 31).
    FollowBottom(state, if (live != null) "live" else messages.lastOrNull()?.id, sentCount)
    if (messages.isEmpty() && live == null) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (modelName.isNotEmpty()) ModelPortrait(modelName, 56.dp)
                Spacer(Modifier.size(12.dp))
                Text(
                    if (modelName.isNotEmpty()) "Say hello to $modelName" else "Pick a model to start",
                    style = MaterialTheme.typography.titleMedium,
                    color = Slop.palette.inkMuted,
                )
            }
        }
        return
    }
    LazyColumn(
        modifier.fillMaxWidth(),
        state = state,
        reverseLayout = true,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.Bottom),
    ) {
        if (live != null) {
            item(key = "live") {
                Answer(
                    modelName = modelName,
                    text = live.text,
                    thinking = live.thinking,
                    writing = live.isWriting,
                    note = live.error ?: live.note ?: if (live.phase == ReplyPhase.STOPPED) "Stopped." else null,
                    failed = live.phase == ReplyPhase.FAILED,
                    canRegenerate = !live.isWriting,
                    onRegenerate = onRegenerate,
                )
            }
        }
        items(messages.asReversed(), key = { it.id }) { m ->
            if (m.role == ChatMessage.USER) {
                YourMessage(
                    text = m.content,
                    photos = photos[m.id].orEmpty(),
                    photoPath = photoPath,
                    stillSent = m.id in sent,
                    explain = m.id == newestDropped,
                    onSendAgain = onSendAgain,
                    canEdit = m.id == lastYours && !writing,
                    onEdit = { onEdit(m.content) },
                )
            } else {
                Answer(
                    // The chat's current model by its shown name; an earlier model by its id.
                    modelName = if (m.model == null || m.model == currentModel) modelName else displayName(m.model, null),
                    text = m.content,
                    thinking = m.thinking,
                    writing = false,
                    note = when (m.state) {
                        MessageRow.STOPPED -> "Stopped."
                        MessageRow.FAILED -> m.error ?: "This answer failed."
                        else -> m.error
                    },
                    failed = m.state == MessageRow.FAILED,
                    canRegenerate = m.id == lastAnswer && !writing,
                    onRegenerate = onRegenerate,
                )
            }
        }
    }
}

/**
 * Your message: its photos above the bubble (decision 38). A photo the
 * model no longer gets is dimmed and labeled; tapping offers "Send again".
 * The newest such photo explains why, once per chat.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun YourMessage(
    text: String,
    photos: List<PhotoRow>,
    photoPath: (PhotoRow) -> String,
    stillSent: Boolean,
    explain: Boolean,
    onSendAgain: (PhotoRow) -> Unit,
    canEdit: Boolean,
    onEdit: () -> Unit,
) {
    val p = Slop.palette
    var offer by remember { mutableStateOf<PhotoRow?>(null) }
    Column(Modifier.fillMaxWidth().padding(start = 48.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (photos.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                photos.forEach { photo ->
                    val size = if (photos.size == 1) 168.dp else 96.dp
                    Box(
                        Modifier
                            .alpha(if (stillSent) 1f else 0.45f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = !stillSent, onClickLabel = "Send again") { offer = photo },
                    ) {
                        PhotoThumb(photoPath(photo), size)
                    }
                }
            }
            if (!stillSent) {
                Row(
                    Modifier.clip(SlopShapes.pill).background(p.sunken).padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("No longer sent", style = MaterialTheme.typography.labelSmall, color = p.inkMuted)
                }
                if (explain) {
                    Text(
                        "Photos go with your next ${PhotoWindow.FOLLOWING} messages; after that the model only remembers " +
                            "what it said about them. Tap one to send it again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = p.inkFaint,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
        if (text.isNotBlank()) YourBubble(text, canEdit, onEdit)
    }
    offer?.let { photo ->
        AlertDialog(
            onDismissRequest = { offer = null },
            title = { Text("Send this photo again?") },
            text = { Text("It goes back into the message box, to send with your next message.") },
            confirmButton = { TextButton(onClick = { onSendAgain(photo); offer = null }) { Text("Add to message") } },
            dismissButton = { TextButton(onClick = { offer = null }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun YourBubble(text: String, canEdit: Boolean, onEdit: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val copy = rememberCopy()
    val haptics = LocalHapticFeedback.current
    Box(contentAlignment = Alignment.CenterEnd) {
        Box {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = Slop.palette.ink,
                modifier = Modifier
                    .clip(SlopShapes.chatBubble)
                    .background(Slop.space.accentSoft)
                    .combinedClickable(onClick = {}, onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menu = true
                    })
                    .padding(horizontal = 16.dp, vertical = 11.dp),
            )
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Copy") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) }, onClick = { menu = false; copy(text) })
                if (canEdit) {
                    DropdownMenuItem(text = { Text("Edit") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) }, onClick = { menu = false; onEdit() })
                }
            }
        }
    }
}

@Composable
private fun Answer(
    modelName: String,
    text: String,
    thinking: String?,
    writing: Boolean,
    note: String?,
    failed: Boolean,
    canRegenerate: Boolean,
    onRegenerate: () -> Unit,
) {
    val p = Slop.palette
    val copy = rememberCopy()
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ModelPortrait(modelName, 24.dp, writing = writing)
            Spacer(Modifier.width(8.dp))
            Text(modelName, style = MaterialTheme.typography.labelLarge, color = p.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.padding(start = 32.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (thinking != null) ThinkingPart(thinking)
            if (text.isNotEmpty()) Markdown(text)
            if (writing && text.isEmpty()) WorkingDots()
            if (note != null) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = if (failed) p.attention else p.inkFaint, modifier = Modifier.padding(top = 4.dp))
            }
            if (!writing) {
                Row(Modifier.padding(top = 2.dp)) {
                    if (text.isNotEmpty()) {
                        IconButton(onClick = { copy(text) }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy answer", tint = p.inkFaint, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (canRegenerate) {
                        IconButton(onClick = onRegenerate, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Answer again", tint = p.inkFaint, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberCopy(): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    return remember(clipboard, scope) {
        { text -> scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("SlopBuddy", text))) } }
    }
}

@Composable
private fun Composer(
    field: TextFieldState,
    writing: Boolean,
    editing: Boolean,
    enabled: Boolean,
    modelName: String?,
    photos: List<String>,
    preparing: Int,
    problem: String?,
    onAddPhotos: (List<Uri>) -> Unit,
    onRemovePhoto: (Int) -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onCancelEdit: () -> Unit,
) {
    val p = Slop.palette
    val haptics = LocalHapticFeedback.current
    // Android's photo picker: no permission, and only the photos you choose reach the app (decision 38).
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(RunImage.MAX_PER_MESSAGE)) { uris ->
        if (uris.isNotEmpty()) onAddPhotos(uris)
    }
    // Editing changes the words only; photos go with a new message.
    val canAttach = enabled && !editing && !writing
    val hasText = field.text.isNotBlank() || (canAttach && photos.isNotEmpty() && preparing == 0)
    Column {
        if (problem != null) {
            Text(problem, style = MaterialTheme.typography.bodySmall, color = p.attention, modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp))
        }
        if (!editing) PhotoStrip(photos, preparing, onRemovePhoto, Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
        if (editing) {
            Row(Modifier.padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Editing your last message", style = MaterialTheme.typography.labelMedium, color = Slop.space.accent, modifier = Modifier.weight(1f))
                IconButton(onClick = onCancelEdit, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Cancel editing", tint = p.inkMuted, modifier = Modifier.size(18.dp))
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 12.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            IconButton(
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                enabled = canAttach && photos.size + preparing < RunImage.MAX_PER_MESSAGE,
                modifier = Modifier.size(52.dp),
            ) {
                Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = "Add photos", tint = if (canAttach) p.inkMuted else p.inkFaint)
            }
            Spacer(Modifier.width(4.dp))
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp)
                    .clip(SlopShapes.chatInput)
                    .background(p.raised)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (field.text.isEmpty()) {
                    Text(
                        if (modelName != null) "Message $modelName" else "Pick a model first",
                        style = MaterialTheme.typography.bodyLarge,
                        color = p.inkFaint,
                    )
                }
                BasicTextField(
                    state = field,
                    enabled = enabled,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = p.ink),
                    cursorBrush = SolidColor(Slop.space.accent),
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.width(8.dp))
            // While an answer is written the button stops it; sending waits until it is done.
            val mode = when {
                writing -> "stop"
                hasText && enabled -> "send"
                else -> "idle"
            }
            AnimatedContent(
                mode,
                transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.8f)) togetherWith (fadeOut() + scaleOut(targetScale = 0.8f)) },
                label = "chatComposerAction",
            ) { m ->
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        if (m == "stop") {
                            onStop()
                        } else {
                            onSend(field.text.toString())
                            field.clearText()
                        }
                    },
                    enabled = m != "idle",
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(if (m == "idle") p.raised else Slop.space.accent),
                ) {
                    Icon(
                        if (m == "stop") Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.Send,
                        contentDescription = if (m == "stop") "Stop" else "Send",
                        tint = if (m == "idle") p.inkFaint else Slop.space.onAccent,
                    )
                }
            }
        }
    }
}
