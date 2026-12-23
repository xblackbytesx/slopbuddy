// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.agents

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xblackbytesx.slopbuddy.protocol.hermes.ModelOptions
import com.xblackbytesx.slopbuddy.protocol.hermes.RunModel
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes

/** "local/qwen3-30b-a3b" reads "qwen3-30b-a3b". */
internal fun shortModel(id: String): String = id.substringAfterLast('/').ifBlank { id }

/**
 * The session's model under the title (decision 33): the picked one, or
 * the agent's default. Brass and squircle-cornered, like the rest of the
 * Agents space.
 */
@Composable
fun SessionModelChip(picked: RunModel?, default: RunModel?, enabled: Boolean, onClick: () -> Unit) {
    val p = Slop.palette
    val label = when {
        picked != null -> shortModel(picked.model)
        default != null -> "Default · " + shortModel(default.model)
        else -> "Default model"
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), horizontalArrangement = Arrangement.Center) {
        Row(
            Modifier
                .clip(SlopShapes.agentInput)
                .background(if (picked != null) Slop.space.accentSoft else p.raised)
                .clickable(enabled = enabled, onClickLabel = "Change model", onClick = onClick)
                .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = if (enabled) p.ink else p.inkFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = p.inkMuted, modifier = Modifier.size(18.dp))
        }
    }
}

internal sealed interface PickRow {
    data class Provider(val slug: String, val name: String) : PickRow
    data class Model(val model: RunModel) : PickRow
}

/**
 * The rows for [query]: each provider followed by its matching models. The agent's current provider comes first,
 * then the ones declared in its own config, then catalogs, each group in
 * Hermes's order (decision 33), so a big catalog never buries your own.
 */
internal fun pickRows(options: ModelOptions, query: String): List<PickRow> {
    val q = query.trim()
    return buildList {
        val ordered = options.providers.distinctBy { it.slug }.sortedBy { if (it.isCurrent) 0 else if (it.isUserDefined) 1 else 2 }
        for (provider in ordered) {
            val models = provider.models.distinct().filter { q.isEmpty() || it.contains(q, ignoreCase = true) || (provider.name ?: "").contains(q, ignoreCase = true) }
            if (models.isEmpty()) continue
            add(PickRow.Provider(provider.slug, provider.name ?: provider.slug))
            models.forEach { add(PickRow.Model(RunModel(it, provider.slug))) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentModelPicker(
    agentName: String,
    models: ModelsUi,
    picked: RunModel?,
    onRetry: () -> Unit,
    onPick: (RunModel?) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = Slop.palette
    @Suppress("DEPRECATION")
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val search = rememberTextFieldState()
    LaunchedEffect(Unit) { onRetry() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, shape = SlopShapes.sheet, containerColor = p.surface) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text("Model for this session", style = MaterialTheme.typography.titleLarge, color = p.ink)
            Spacer(Modifier.size(4.dp))
            Text(
                "Used for your next messages here. $agentName keeps its own default everywhere else.",
                style = MaterialTheme.typography.bodySmall,
                color = p.inkMuted,
            )
            Spacer(Modifier.size(14.dp))
            Row(
                Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(SlopShapes.agentInput).background(p.raised).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = p.inkFaint, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (search.text.isEmpty()) Text("Search models", style = MaterialTheme.typography.bodyLarge, color = p.inkFaint)
                    BasicTextField(
                        state = search,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = p.ink),
                        cursorBrush = SolidColor(Slop.space.accent),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        val options = models.options
        val query = search.text.toString()
        val rows = remember(options, query) { options?.let { pickRows(it, query) }.orEmpty() }
        LazyColumn(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when {
                options == null && models.error != null -> item(key = "error") {
                    Column(Modifier.padding(8.dp)) {
                        Text(models.error, style = MaterialTheme.typography.bodyMedium, color = p.inkMuted)
                        TextButton(onClick = onRetry) { Text("Try again") }
                    }
                }
                options == null -> item(key = "loading") { Box(Modifier.padding(12.dp)) { WorkingDots() } }
                else -> {
                    if (query.isBlank()) {
                        item(key = "default") {
                            ModelRow(
                                title = "Agent default",
                                subtitle = options.model?.let { shortModel(it) + (options.provider?.let { p -> " · $p" } ?: "") },
                                selected = picked == null,
                                onClick = { onPick(null) },
                            )
                        }
                    }
                    if (rows.isEmpty()) {
                        item(key = "none") {
                            Text(
                                if (query.isBlank()) "$agentName lists no other models." else "No model matches “$query”.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = p.inkMuted,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                    items(rows, key = { row -> if (row is PickRow.Model) "m:${row.model.provider}/${row.model.model}" else "h:${(row as PickRow.Provider).slug}" }) { row ->
                        when (row) {
                            is PickRow.Model -> {
                                val (model, provider) = row.model
                                val short = shortModel(model)
                                ModelRow(
                                    title = short,
                                    subtitle = model.takeIf { it != short },
                                    selected = picked?.model == model && (picked.provider == null || picked.provider == provider),
                                    onClick = { onPick(row.model) },
                                )
                            }
                            is PickRow.Provider -> Text(
                                row.name.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = p.inkFaint,
                                modifier = Modifier.padding(start = 10.dp, top = 16.dp, bottom = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelRow(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    val p = Slop.palette
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(SlopShapes.agentInput)
            .background(if (selected) Slop.space.accentSoft else p.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = p.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (selected) Icon(Icons.Rounded.Check, contentDescription = "Current", tint = Slop.space.accent)
    }
}
