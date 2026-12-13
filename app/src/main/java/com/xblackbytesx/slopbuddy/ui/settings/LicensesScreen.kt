// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.xblackbytesx.slopbuddy.BuildConfig
import com.xblackbytesx.slopbuddy.Legal
import com.xblackbytesx.slopbuddy.ui.LicenseTextKey
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Opens one of SlopBuddy's own fixed addresses (its source, a license).
 * Links from models and agents go through LinkConfirm instead (decision 18).
 */
fun openOwnLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // No browser on the phone; nothing else to do.
    }
}

/** SlopBuddy's own notice, then everything it ships with (decision 41). */
@Composable
fun LicensesScreen() {
    val nav = LocalNav.current
    val context = LocalContext.current
    val p = Slop.palette
    Column(Modifier.fillMaxSize()) {
        TopBar(title = "Licenses")
        LazyColumn(
            Modifier.weight(1f).windowInsetsPadding(WindowInsets.navigationBars),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item(key = "slopbuddy") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("SlopBuddy ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    Text(Legal.COPYRIGHT, style = MaterialTheme.typography.bodyMedium, color = p.ink)
                    Text(Legal.NOTICE, style = MaterialTheme.typography.bodySmall, color = p.inkMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { nav.go(LicenseTextKey(Legal.License.AGPL.name)) }) { Text("Read the license") }
                        TextButton(onClick = { openOwnLink(context, Legal.SOURCE_URL) }) { Text("Source code") }
                    }
                }
            }
            item(key = "header") {
                Text(
                    "BUILT WITH",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.inkFaint,
                    modifier = Modifier.padding(top = 20.dp, bottom = 4.dp),
                )
            }
            items(Legal.components, key = { it.name }) { c ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(SlopShapes.agentCard)
                        .clickable(onClickLabel = "Read the license") {
                            val asset = c.license.asset
                            if (asset != null) nav.go(LicenseTextKey(c.license.name)) else c.license.url?.let { openOwnLink(context, it) }
                        }
                        .padding(vertical = 10.dp, horizontal = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(c.name, style = MaterialTheme.typography.bodyLarge, color = p.ink)
                    Text("${c.by} · ${c.license.title}", style = MaterialTheme.typography.bodySmall, color = p.inkMuted)
                    c.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = p.inkMuted) }
                }
            }
        }
    }
}

/** The full text of one bundled license, read from assets off the main thread. */
@Composable
fun LicenseTextScreen(licenseName: String) {
    val context = LocalContext.current
    val license = remember(licenseName) {
        Legal.License.entries.firstOrNull { it.name == licenseName && it.asset != null } ?: Legal.License.AGPL
    }
    var text by remember(license) { mutableStateOf<String?>(null) }
    LaunchedEffect(license) {
        text = withContext(Dispatchers.IO) { context.assets.open(license.asset!!).bufferedReader().use { it.readText() } }
    }
    // License files are hard-wrapped at about 72 columns for terminals; on a
    // phone that wraps twice. Each paragraph is joined into one line and
    // reflowed to the screen, one item per paragraph so a 34 KB text stays
    // cheap to lay out and scroll.
    val paragraphs = remember(text) {
        text?.split(Regex("\n\\s*\n"))
            ?.map { p -> p.lines().joinToString(" ") { it.trim() }.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
    }
    Column(Modifier.fillMaxSize()) {
        TopBar(title = license.title)
        LazyColumn(
            Modifier.weight(1f).windowInsetsPadding(WindowInsets.navigationBars),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(paragraphs) { p -> Text(p, style = MaterialTheme.typography.bodyMedium, color = Slop.palette.ink) }
        }
    }
}
