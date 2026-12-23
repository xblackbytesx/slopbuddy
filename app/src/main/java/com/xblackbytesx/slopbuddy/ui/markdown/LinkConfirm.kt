// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.markdown

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Every link from a model or agent shows its real host before it opens (decision 18). */
@Composable
fun LinkConfirm(url: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val parsed = url.toHttpUrlOrNull()
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (parsed != null) "Open ${parsed.host}?" else "Can't open this link") },
        // What is shown is what opens: the address as it was read, not the text it came from.
        text = { Text(parsed?.toString() ?: url, style = MaterialTheme.typography.bodySmall, color = Slop.palette.inkMuted, maxLines = 6) },
        confirmButton = {
            if (parsed != null) {
                TextButton(onClick = {
                    onDone()
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, parsed.toString().toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: ActivityNotFoundException) {
                        // No browser on the phone; nothing else to do.
                    }
                }) { Text("Open") }
            }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(if (parsed != null) "Cancel" else "OK") } },
    )
}
