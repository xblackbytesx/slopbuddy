// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.common

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Photos in SlopBuddy (decision 37) are only ever files the app prepared
 * itself, read from its own storage. Nothing here loads from the network.
 */
@Composable
fun rememberThumbnail(path: String, size: Dp): ImageBitmap? {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val bitmap by produceState<ImageBitmap?>(null, path, px) {
        value = withContext(Dispatchers.IO) { decodeThumbnail(path, px) }
    }
    return bitmap
}

private fun decodeThumbnail(path: String, px: Int): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= px) sample *= 2
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

/** One photo as a rounded square; [onRemove] adds a small remove button. */
@Composable
fun PhotoThumb(path: String, size: Dp, modifier: Modifier = Modifier, onRemove: (() -> Unit)? = null) {
    val p = Slop.palette
    val image = rememberThumbnail(path, size)
    Box(modifier.size(size)) {
        Box(Modifier.size(size).clip(RoundedCornerShape(14.dp)).background(p.sunken)) {
            if (image != null) {
                Image(image, contentDescription = "Photo", contentScale = ContentScale.Crop, modifier = Modifier.size(size))
            }
        }
        if (onRemove != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(p.ink.copy(alpha = 0.72f))
                    .clickable(onClickLabel = "Remove photo", onClick = onRemove)
                    .semantics { contentDescription = "Remove photo" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, contentDescription = null, tint = p.background, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** The photos waiting in a message box, with a spinner for each still being prepared. */
@Composable
fun PhotoStrip(paths: List<String>, preparing: Int, onRemove: (Int) -> Unit, modifier: Modifier = Modifier) {
    if (paths.isEmpty() && preparing == 0) return
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        paths.forEachIndexed { i, path -> PhotoThumb(path, 72.dp, onRemove = { onRemove(i) }) }
        repeat(preparing) {
            Box(Modifier.size(72.dp).clip(RoundedCornerShape(14.dp)).background(Slop.palette.sunken), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Slop.space.accent)
            }
        }
    }
}

/** A sent photo the agent's server keeps (decision 37): named, not shown. */
@Composable
fun PhotoChip(count: Int, modifier: Modifier = Modifier) {
    val p = Slop.palette
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(p.sunken)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Image, contentDescription = null, tint = p.inkMuted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(if (count == 1) "Photo" else "$count photos", style = MaterialTheme.typography.labelMedium, color = p.inkMuted)
    }
}
