// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.settings

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.backup.BackupError
import com.xblackbytesx.slopbuddy.backup.Preview
import com.xblackbytesx.slopbuddy.backup.RestoreInterrupted
import com.xblackbytesx.slopbuddy.backup.Restored
import com.xblackbytesx.slopbuddy.backup.Section
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.common.rememberSecretState
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RestoreUi(
    val file: Uri? = null,
    val fileName: String? = null,
    val preview: Preview? = null,
    val busy: String? = null,
    val error: String? = null,
    val done: Restored? = null,
)

class RestoreViewModel(private val graph: AppGraph) : ViewModel() {
    private val _ui = MutableStateFlow(RestoreUi())
    val ui: StateFlow<RestoreUi> = _ui.asStateFlow()

    fun pick(uri: Uri) {
        viewModelScope.launch {
            val name = withContext(Dispatchers.IO) {
                runCatching {
                    graph.resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                }.getOrNull()
            }
            _ui.value = RestoreUi(file = uri, fileName = name ?: uri.lastPathSegment?.substringAfterLast('/'))
        }
    }

    fun open(passphrase: String) {
        val uri = _ui.value.file ?: return
        _ui.value = _ui.value.copy(busy = "Opening…", error = null)
        viewModelScope.launch {
            _ui.value = try {
                val preview = withContext(Dispatchers.IO) {
                    val input = graph.resolver.openInputStream(uri) ?: throw BackupError.NotABackup()
                    graph.backups.preview(input, passphrase)
                }
                _ui.value.copy(busy = null, preview = preview)
            } catch (e: Exception) {
                _ui.value.copy(busy = null, error = describe(e))
            }
        }
    }

    fun restore(sections: Set<Section>) {
        val state = _ui.value
        val uri = state.file ?: return
        val preview = state.preview ?: return
        _ui.value = state.copy(busy = "Restoring…", error = null)
        // Goes on if you leave the screen, so it never stops between two chats.
        graph.scope.launch {
            _ui.value = try {
                val done = withContext(Dispatchers.IO) {
                    val input = graph.resolver.openInputStream(uri) ?: throw BackupError.Damaged()
                    graph.backups.restore(input, preview.key, sections)
                }
                _ui.value.copy(busy = null, done = done)
            } catch (e: Exception) {
                _ui.value.copy(busy = null, error = describe(e))
            }
        }
    }

    companion object {
        fun describe(e: Exception): String = when (e) {
            is BackupError.WrongPassphrase -> "Wrong passphrase, or the file is damaged."
            is BackupError.NotABackup -> "That isn't a SlopBuddy backup."
            is BackupError.TooNew -> "This backup was made by a newer SlopBuddy. Update SlopBuddy first."
            is BackupError.Damaged -> "The backup is damaged or incomplete. Nothing on this phone was changed."
            is RestoreInterrupted -> "The restore stopped partway, so only some of it is back. Nothing was deleted; unlock the phone, check its free space and restore again."
            else -> "Couldn't read the file. Nothing on this phone was changed."
        }
    }
}

/**
 * Restore (decision 39): open a backup with its passphrase, see what it
 * holds, then pick connections, chats or both. Nothing on this phone is
 * deleted; the whole file is checked before anything changes.
 */
@Composable
fun RestoreScreen(graph: AppGraph) {
    val vm: RestoreViewModel = viewModel { RestoreViewModel(graph) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val p = Slop.palette
    val passphrase = rememberSecretState()
    var config by remember { mutableStateOf(true) }
    var chats by remember { mutableStateOf(true) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.pick(uri) }

    Column(Modifier.fillMaxSize()) {
        TopBar(title = "Restore")
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val done = ui.done
            val preview = ui.preview
            when {
                done != null -> {
                    Text("Restored", style = MaterialTheme.typography.headlineSmall, color = p.ink)
                    Text(restoredText(done), style = MaterialTheme.typography.bodyMedium, color = p.inkMuted)
                    Button(onClick = { nav.back() }, shape = SlopShapes.pill) { Text("Done") }
                }
                preview != null -> {
                    val m = preview.manifest
                    Column(
                        Modifier.fillMaxWidth().clip(SlopShapes.agentCard).background(p.raised).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(ui.fileName ?: "Backup", style = MaterialTheme.typography.titleSmall, color = p.ink)
                        Text(
                            "Made " + DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                                .format(Instant.ofEpochMilli(m.made).atZone(ZoneId.systemDefault())) + " with SlopBuddy ${m.app}",
                            style = MaterialTheme.typography.bodySmall,
                            color = p.inkMuted,
                        )
                        Text(summary(m), style = MaterialTheme.typography.bodySmall, color = p.inkMuted)
                    }
                    Heading("What to restore")
                    val hasConfig = m.config != null
                    val hasChats = m.chats != null
                    Check(
                        "Connections and settings",
                        if (hasConfig) "Agents and chat servers with their keys. The same ones on this phone are replaced; others stay." else "Not in this backup.",
                        config && hasConfig, enabled = hasConfig,
                    ) { config = it }
                    Check(
                        "Chats",
                        if (hasChats) "Chats missing here are added. A chat that is newer on this phone stays as it is." else "Not in this backup.",
                        chats && hasChats, enabled = hasChats,
                    ) { chats = it }
                    val sections = buildSet { if (config && hasConfig) add(Section.CONFIG); if (chats && hasChats) add(Section.CHATS) }
                    Button(onClick = { vm.restore(sections) }, enabled = sections.isNotEmpty() && ui.busy == null, shape = SlopShapes.pill) { Text("Restore") }
                }
                ui.file != null -> {
                    Text(ui.fileName ?: "Backup file", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    PassphraseField(passphrase, label = "Passphrase of this backup")
                    Button(onClick = { vm.open(passphrase.text.toString().trim()) }, enabled = passphrase.text.isNotBlank() && ui.busy == null, shape = SlopShapes.pill) {
                        Text("Open")
                    }
                    OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }, shape = SlopShapes.pill) { Text("Choose another file") }
                }
                else -> {
                    Text(
                        "Pick a SlopBuddy backup, made by hand or automatically. You'll see what it holds before anything changes, " +
                            "and choose connections, chats or both.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.inkMuted,
                    )
                    Button(onClick = { pick.launch(arrayOf("*/*")) }, shape = SlopShapes.pill) { Text("Choose a backup file…") }
                }
            }
            ui.busy?.let { Busy(it) }
            ui.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = p.attention) }
        }
    }
}

internal fun restoredText(r: Restored): String = buildList {
    if (r.agents > 0 || r.servers > 0) add("${count(r.agents, "agent")} and ${count(r.servers, "chat server")}, keys included.")
    if (r.chats > 0) add("${count(r.chats, "chat")}.")
    if (r.chatsKept > 0) add("${count(r.chatsKept, "chat")} newer on this phone stayed as ${if (r.chatsKept == 1) "it was" else "they were"}.")
    if (isEmpty()) add("Nothing needed restoring.")
}.joinToString(" ")
