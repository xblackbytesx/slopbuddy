// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.common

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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SubdirectoryArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.xblackbytesx.slopbuddy.protocol.hermes.RunImage
import com.xblackbytesx.slopbuddy.ui.theme.Slop

/** What the message box's one button does right now. [STEER] adds to the agent's running task. */
enum class BoxAction { NONE, SEND, STEER, STOP }

/** How the box looks in its space: squircles for agents, circles and pills for chats (decision 11). */
class BoxLook(val input: Shape, val button: Shape, val idle: Color, val stop: Color, val onStop: Color)

/**
 * The message box of sessions and chats: photos, words, and one button
 * that changes meaning. Photos come from Android's photo picker: no
 * permission, and only the ones you choose reach the app (decisions 37, 38).
 */
@Composable
fun MessageBox(
    field: TextFieldState,
    hint: String,
    action: BoxAction,
    onAction: (BoxAction) -> Unit,
    look: BoxLook,
    photoCount: Int,
    canAttach: Boolean,
    onAddPhotos: (List<Uri>) -> Unit,
    enabled: Boolean = true,
) {
    val p = Slop.palette
    val haptics = LocalHapticFeedback.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(RunImage.MAX_PER_MESSAGE)) { uris ->
        if (uris.isNotEmpty()) onAddPhotos(uris)
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        IconButton(
            onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            enabled = canAttach && photoCount < RunImage.MAX_PER_MESSAGE,
            modifier = Modifier.size(52.dp),
        ) {
            Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = "Add photos", tint = if (canAttach) p.inkMuted else p.inkFaint)
        }
        Spacer(Modifier.width(4.dp))
        Box(
            Modifier
                .weight(1f)
                .heightIn(min = 52.dp)
                .clip(look.input)
                .background(p.raised)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (field.text.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = p.inkFaint)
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
        AnimatedContent(
            action,
            transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.8f)) togetherWith (fadeOut() + scaleOut(targetScale = 0.8f)) },
            label = "messageBoxAction",
        ) { a ->
            IconButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    onAction(a)
                },
                // The button that fades out can still be tapped; only the current one counts.
                enabled = a != BoxAction.NONE && a == action,
                modifier = Modifier
                    .size(52.dp)
                    .clip(look.button)
                    .background(
                        when (a) {
                            BoxAction.NONE -> look.idle
                            BoxAction.STOP -> look.stop
                            BoxAction.SEND, BoxAction.STEER -> Slop.space.accent
                        },
                    ),
            ) {
                Icon(
                    when (a) {
                        BoxAction.STOP -> Icons.Rounded.Stop
                        BoxAction.STEER -> Icons.Rounded.SubdirectoryArrowRight
                        BoxAction.NONE, BoxAction.SEND -> Icons.AutoMirrored.Rounded.Send
                    },
                    contentDescription = when (a) {
                        BoxAction.STOP -> "Stop"
                        BoxAction.STEER -> "Add to the running task"
                        BoxAction.NONE, BoxAction.SEND -> "Send"
                    },
                    tint = when (a) {
                        BoxAction.NONE -> p.inkFaint
                        BoxAction.STOP -> look.onStop
                        BoxAction.SEND, BoxAction.STEER -> Slop.space.onAccent
                    },
                )
            }
        }
    }
}

/**
 * Puts [text] into the box once: a share's words (decision 36), or your own
 * after a send that failed. Words typed meanwhile stay, below it.
 */
@Composable
fun FillOnce(field: TextFieldState, text: String?, onFilled: () -> Unit) {
    LaunchedEffect(text) {
        if (text != null) {
            field.setTextAndPlaceCursorAtEnd(if (field.text.isBlank()) text else "$text\n${field.text}")
            onFilled()
        }
    }
}
