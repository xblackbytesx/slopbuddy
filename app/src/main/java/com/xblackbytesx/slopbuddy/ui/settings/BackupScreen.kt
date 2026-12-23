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
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.backup.AutoBackup
import com.xblackbytesx.slopbuddy.backup.BackupCrypto
import com.xblackbytesx.slopbuddy.backup.Backups
import com.xblackbytesx.slopbuddy.backup.Manifest
import com.xblackbytesx.slopbuddy.backup.Passphrase
import com.xblackbytesx.slopbuddy.backup.Section
import com.xblackbytesx.slopbuddy.ui.common.SecretField
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.common.relativeTime
import com.xblackbytesx.slopbuddy.ui.common.rememberSecretState
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import java.io.IOException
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

    /** What you chose, kept here so it is still the same when Android's save dialog comes back. */
    var config by mutableStateOf(true)
    var chats by mutableStateOf(true)
    val include: Set<Section> get() = buildSet { if (config) add(Section.CONFIG); if (chats) add(Section.CHATS) }

    private class Request(val passphrase: String, val include: Set<Section>)
    private var request: Request? = null

    /** Remembers what was confirmed, before a system dialog asks where it goes. */
    fun confirmed(passphrase: String, include: Set<Section>) { request = Request(passphrase, include) }

    private var words: List<String>? = null

    suspend fun suggest(): String {
        val list = words ?: withContext(Dispatchers.IO) { graph.wordlist() }.also { words = it }
        return Passphrase.suggest(list)
    }

    /** Goes on if you leave the screen: half a backup helps nobody. */
    fun write(uri: Uri) {
        val asked = request
        request = null
        _ui.value = BackupUi(busy = "Encrypting…")
        graph.scope.launch {
            _ui.value = try {
                // Android ended the app behind its own dialog: what you confirmed is gone, so ask again.
                if (asked == null) throw IOException("no request")
                val key = withContext(Dispatchers.Default) { BackupCrypto.derive(asked.passphrase) }
                val m = withContext(Dispatchers.IO) {
                    val out = graph.resolver.openOutputStream(uri, "wt") ?: throw IOException("no stream")
                    graph.backups.write(out, key, asked.include)
                }
                BackupUi(done = "Saved. " + summary(m))
            } catch (e: Exception) {
                val gone = withContext(Dispatchers.IO) { deleted(uri) }
                val left = if (gone) "Nothing was kept." else "Delete the unfinished file yourself."
                BackupUi(error = if (asked == null) "SlopBuddy was closed meanwhile. Please try again. $left" else "Couldn't save the backup there. $left")
            }
        }
    }

    private fun deleted(uri: Uri): Boolean = try {
        DocumentsContract.deleteDocument(graph.resolver, uri)
    } catch (e: Exception) {
        false // Not every place that can save a file can delete one.
    }

    fun setUpAuto(tree: Uri) {
        val asked = request
        request = null
        if (asked == null) {
            _ui.value = BackupUi(error = "SlopBuddy was closed meanwhile. Please try again.")
            return
        }
        _ui.value = BackupUi(busy = "Setting up and making the first backup…")
        graph.scope.launch {
            _ui.value = try {
                withContext(Dispatchers.IO) { graph.resolver.takePersistableUriPermission(tree, AutoBackup.TREE_FLAGS) }
                graph.autoBackup.setUp(tree, asked.passphrase)
                BackupUi()
            } catch (e: Exception) {
                BackupUi(error = "Couldn't use that folder. Pick another one.")
            }
        }
    }

    fun runAutoNow() {
        _ui.value = BackupUi(busy = "Backing up…")
        graph.scope.launch {
            graph.autoBackup.runNow()
            _ui.value = BackupUi()
        }
    }

    fun turnOffAuto() {
        graph.scope.launch { graph.autoBackup.turnOff() }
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
    val passphrase = rememberSecretState()
    val include = vm.include
    val ok = Passphrase.acceptable(passphrase.text.toString())

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) vm.write(uri)
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.setUpAuto(uri)
    }
    /** Keys leave the phone only after you prove it's you (decision 39). */
    fun confirm(include: Set<Section>, then: () -> Unit) {
        val words = passphrase.text.toString().trim()
        scope.launch {
            vm.clear()
            val sure = Section.CONFIG !in include ||
                (activity != null && graph.confirmIdentity(activity, "Back up SlopBuddy", "Your keys go into the backup, encrypted"))
            if (sure) {
                vm.confirmed(words, include)
                then()
            }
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
            Check("Connections and settings", "Agents and chat servers with their keys, models picked per session, the theme.", vm.config) { vm.config = it }
            Check("Chats", "Every chat with its messages and photos.", vm.chats) { vm.chats = it }
            Button(
                onClick = { confirm(include) { save.launch(Backups.fileName(System.currentTimeMillis())) } },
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
                OutlinedButton(onClick = { confirm(Section.entries.toSet()) { folder.launch(null) } }, enabled = ok && ui.busy == null, shape = SlopShapes.pill) {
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
    val p = Slop.palette
    Column {
        SecretField(state, label, "passphrase", Passphrase.hint(state.text.toString()), SlopShapes.agentInput)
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
