// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.settings

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.backup.AutoBackup
import com.xblackbytesx.slopbuddy.backup.BackupCrypto
import com.xblackbytesx.slopbuddy.backup.Backups
import com.xblackbytesx.slopbuddy.backup.Manifest
import com.xblackbytesx.slopbuddy.backup.Passphrase
import com.xblackbytesx.slopbuddy.backup.Section
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.common.relativeTime
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BackupUi(val busy: String? = null, val done: String? = null, val error: String? = null)

class BackupViewModel(private val graph: AppGraph) : ViewModel() {
    private val _ui = MutableStateFlow(BackupUi())
    val ui: StateFlow<BackupUi> = _ui.asStateFlow()
    val auto = graph.autoBackup.state

    private var words: List<String>? = null

    suspend fun suggest(): String {
        val list = words ?: withContext(Dispatchers.IO) { graph.wordlist() }.also { words = it }
        return Passphrase.suggest(list)
    }

    fun write(uri: Uri, passphrase: String, include: Set<Section>) {
        _ui.value = BackupUi(busy = "Encrypting…")
        viewModelScope.launch {
            _ui.value = try {
                val key = withContext(Dispatchers.Default) { BackupCrypto.derive(passphrase) }
                val out = withContext(Dispatchers.IO) { graph.resolver.openOutputStream(uri, "w") } ?: error("no stream")
                val m = graph.backups.write(out, key, include)
                BackupUi(done = "Saved. " + summary(m))
            } catch (e: Exception) {
                withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(graph.resolver, uri) } }
                BackupUi(error = "Couldn't save the backup there. Nothing was kept.")
            }
        }
    }

    fun setUpAuto(tree: Uri, passphrase: String) {
        _ui.value = BackupUi(busy = "Setting up and making the first backup…")
        viewModelScope.launch {
            _ui.value = try {
                withContext(Dispatchers.IO) { graph.resolver.takePersistableUriPermission(tree, AutoBackup.TREE_FLAGS) }
                graph.autoBackup.setUp(tree, passphrase)
                BackupUi()
            } catch (e: Exception) {
                BackupUi(error = "Couldn't use that folder. Pick another one.")
            }
        }
    }

    fun runAutoNow() {
        _ui.value = BackupUi(busy = "Backing up…")
        viewModelScope.launch {
            graph.autoBackup.runNow()
            _ui.value = BackupUi()
        }
    }

    fun turnOffAuto() {
        viewModelScope.launch { graph.autoBackup.turnOff() }
    }

    fun clear() { _ui.value = BackupUi() }
}

/** "2 agents, 1 chat server · 143 chats, 12 photos" */
internal fun summary(m: Manifest): String = listOfNotNull(
    m.config?.let { "${count(it.agents, "agent")}, ${count(it.servers, "chat server")}" },
    m.chats?.let { "${count(it.chats, "chat")}, ${count(it.photos, "photo")}" },
).joinToString(" · ")

internal fun count(n: Int, word: String) = if (n == 1) "1 $word" else "$n ${word}s"

/**
 * Backups (decision 39): make one by hand, or turn on a daily one to a
 * folder. Both are encrypted with your passphrase; SlopBuddy never keeps
 * it. Keys only go in after your fingerprint or screen lock.
 */
@Composable
fun BackupScreen(graph: AppGraph) {
    val vm: BackupViewModel = viewModel { BackupViewModel(graph) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val auto by vm.auto.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val p = Slop.palette
    val passphrase = rememberTextFieldState()
    var config by remember { mutableStateOf(true) }
    var chats by remember { mutableStateOf(true) }
    val include = buildSet { if (config) add(Section.CONFIG); if (chats) add(Section.CHATS) }
    val ok = Passphrase.acceptable(passphrase.text.toString())

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) vm.write(uri, passphrase.text.toString().trim(), include)
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.setUpAuto(uri, passphrase.text.toString().trim())
    }
    /** Keys leave the phone only after you prove it's you (decision 39). */
    fun confirmed(keys: Boolean, then: () -> Unit) {
        scope.launch {
            vm.clear()
            if (!keys || activity == null || graph.confirmIdentity(activity, "Back up SlopBuddy", "Your keys go into the backup, encrypted")) then()
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(title = "Backups")
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                "A backup is one file, encrypted with a passphrase you choose. Keep it anywhere: SlopBuddy never stores the passphrase, " +
                    "and without it nobody can open the file, you included.",
                style = MaterialTheme.typography.bodyMedium,
                color = p.inkMuted,
            )
            PassphraseField(passphrase, label = "Passphrase") {
                TextButton(onClick = { scope.launch { passphrase.setTextAndPlaceCursorAtEnd(vm.suggest()) } }) { Text("Suggest one") }
            }

            Heading("Back up now")
            Check("Connections and settings", "Agents and chat servers with their keys, models picked per session, the theme.", config) { config = it }
            Check("Chats", "Every chat with its messages and photos.", chats) { chats = it }
            Button(
                onClick = { confirmed(Section.CONFIG in include) { save.launch(Backups.fileName(System.currentTimeMillis())) } },
                enabled = ok && include.isNotEmpty() && ui.busy == null,
                shape = SlopShapes.pill,
            ) { Text("Choose where to save…") }

            Heading("Automatic backups")
            if (!auto.on) {
                Text(
                    "Once a day, when you leave SlopBuddy, an encrypted backup of everything goes to a folder you pick, for example one " +
                        "Syncthing or Nextcloud keeps in sync. The newest ${AutoBackup.KEEP} are kept. It uses the passphrase above, " +
                        "turned into a key this phone keeps locked in its keystore.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.inkMuted,
                )
                OutlinedButton(onClick = { confirmed(keys = true) { folder.launch(null) } }, enabled = ok && ui.busy == null, shape = SlopShapes.pill) {
                    Text("Choose a folder…")
                }
            } else {
                Column(
                    Modifier.fillMaxWidth().clip(SlopShapes.agentCard).background(p.raised).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Daily to ${auto.folder ?: "your folder"}", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    Text(
                        auto.last?.let { "Last backup " + relativeTime(it / 1000.0) } ?: "No backup yet",
                        style = MaterialTheme.typography.bodySmall,
                        color = p.inkMuted,
                    )
                    auto.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = p.attention) }
                    Row {
                        TextButton(onClick = vm::runAutoNow, enabled = ui.busy == null) { Text("Back up now") }
                        TextButton(onClick = vm::turnOffAuto) { Text("Turn off", color = p.attention) }
                    }
                }
            }

            ui.busy?.let { Busy(it) }
            ui.done?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = p.ink) }
            ui.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = p.attention) }
        }
    }
}

@Composable
internal fun PassphraseField(state: TextFieldState, label: String, extra: @Composable () -> Unit = {}) {
    var show by remember { mutableStateOf(false) }
    val p = Slop.palette
    Column {
        OutlinedSecureTextField(
            state = state,
            label = { Text(label) },
            textObfuscationMode = if (show) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
            supportingText = { Passphrase.hint(state.text.toString())?.let { Text(it) } },
            trailingIcon = {
                IconButton(onClick = { show = !show }) {
                    Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, contentDescription = if (show) "Hide passphrase" else "Show passphrase")
                }
            },
            shape = SlopShapes.agentInput,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Lose it and the backup can't be opened.", style = MaterialTheme.typography.bodySmall, color = p.inkFaint, modifier = Modifier.weight(1f))
            extra()
        }
    }
}

@Composable
internal fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = Slop.palette.ink, modifier = Modifier.padding(top = 10.dp))
}

@Composable
internal fun Check(title: String, body: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val p = Slop.palette
    Row(
        Modifier
            .fillMaxWidth()
            .clip(SlopShapes.agentCard)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (enabled) p.ink else p.inkFaint)
            Text(body, style = MaterialTheme.typography.bodySmall, color = p.inkMuted)
        }
    }
}

@Composable
internal fun Busy(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.padding(end = 12.dp).width(20.dp), strokeWidth = 2.dp, color = Slop.space.accent)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Slop.palette.inkMuted)
    }
}
