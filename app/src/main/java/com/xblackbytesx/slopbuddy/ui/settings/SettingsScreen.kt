// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.BuildConfig
import com.xblackbytesx.slopbuddy.Legal
import com.xblackbytesx.slopbuddy.agents.Activity
import com.xblackbytesx.slopbuddy.data.Agent
import com.xblackbytesx.slopbuddy.data.ChatServer
import com.xblackbytesx.slopbuddy.data.ServerKind
import com.xblackbytesx.slopbuddy.ui.AddServerKey
import com.xblackbytesx.slopbuddy.ui.BackupKey
import com.xblackbytesx.slopbuddy.ui.LicensesKey
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.RestoreKey
import com.xblackbytesx.slopbuddy.ui.agents.hostOf
import com.xblackbytesx.slopbuddy.ui.chats.ModelPortrait
import com.xblackbytesx.slopbuddy.ui.common.Portrait
import com.xblackbytesx.slopbuddy.ui.common.SirSlopALot
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.common.notificationsAllowed
import com.xblackbytesx.slopbuddy.ui.common.openNotificationSettings
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import com.xblackbytesx.slopbuddy.ui.theme.ThemeMode
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(graph: AppGraph) {
    val theme by graph.prefs.theme.collectAsStateWithLifecycle()
    val agents by graph.hub.agents.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<String?>(null) }
    var forgetting by remember { mutableStateOf<Agent?>(null) }
    val servers by graph.servers.servers.collectAsStateWithLifecycle()
    var removing by remember { mutableStateOf<ChatServer?>(null) }
    val nav = LocalNav.current
    val p = Slop.palette

    Column(Modifier.fillMaxSize()) {
        TopBar(title = null)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            Text("Settings", style = MaterialTheme.typography.displaySmall, color = p.ink)

            problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = p.attention) }

            Section("Look") {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { i, mode ->
                        SegmentedButton(
                            selected = theme == mode,
                            onClick = { graph.prefs.setTheme(mode) },
                            shape = SegmentedButtonDefaults.itemShape(i, ThemeMode.entries.size),
                        ) {
                            Text(
                                when (mode) {
                                    ThemeMode.SYSTEM -> "System"
                                    ThemeMode.LIGHT -> "Light"
                                    ThemeMode.DARK -> "Dark"
                                },
                            )
                        }
                    }
                }
                val trueBlack by graph.prefs.trueBlack.collectAsStateWithLifecycle()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(SlopShapes.agentCard)
                        .toggleable(value = trueBlack, role = Role.Switch, onValueChange = graph.prefs::setTrueBlack)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("True black", style = MaterialTheme.typography.titleSmall, color = p.ink)
                        Text(
                            if (theme == ThemeMode.LIGHT) "Pure black for OLED screens, when the theme is dark."
                            else "Pure black for OLED screens whenever the theme is dark.",
                            style = MaterialTheme.typography.bodySmall,
                            color = p.inkMuted,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = trueBlack, onCheckedChange = null)
                }
            }

            Section("Agents") {
                val list = agents.orEmpty()
                if (list.isEmpty()) {
                    Text("No agents connected.", style = MaterialTheme.typography.bodyMedium, color = p.inkMuted)
                }
                list.forEach { agent ->
                    Row(
                        Modifier.fillMaxWidth().clip(SlopShapes.agentCard).background(p.raised).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Portrait(agent.name, agent.hue, Activity.IDLE, 36.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(agent.name, style = MaterialTheme.typography.titleSmall, color = p.ink)
                            Text(hostOf(agent), style = MaterialTheme.typography.bodySmall, color = p.inkMuted)
                        }
                        TextButton(onClick = { forgetting = agent }) { Text("Forget", color = p.attention) }
                    }
                }
            }

            Section("Chat servers") {
                servers.orEmpty().forEach { server ->
                    Row(
                        Modifier.fillMaxWidth().clip(SlopShapes.chatInput).background(p.raised).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ModelPortrait(server.name, 36.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(server.name, style = MaterialTheme.typography.titleSmall, color = p.ink)
                            Text(
                                (if (server.kind == ServerKind.CONVERGE) "Converge · " else "") + server.baseUrl.removePrefix("https://"),
                                style = MaterialTheme.typography.bodySmall,
                                color = p.inkMuted,
                                maxLines = 1,
                            )
                        }
                        TextButton(onClick = { removing = server }) { Text("Remove", color = p.attention) }
                    }
                }
                TextButton(onClick = { nav.go(AddServerKey) }) { Text("Add a server") }
            }

            Section("Notifications") {
                val context = LocalContext.current
                // Read again each time Settings shows, so coming back from Android's settings is current.
                val allowed = remember(LocalLifecycleOwner.current.lifecycle.currentStateAsState().value) { notificationsAllowed(context) }
                Text(
                    if (allowed) {
                        "On. SlopBuddy tells you when an agent needs you or finishes, and when a chat answer is ready while you are away. " +
                            "What shows on the lock screen follows your phone's setting for sensitive notifications."
                    } else {
                        "Off. SlopBuddy can't tell you when an agent needs you while you are away."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.inkMuted,
                )
                TextButton(onClick = { openNotificationSettings(context) }) { Text(if (allowed) "Choose what you hear" else "Turn on in Android settings") }
            }

            Section("Backups") {
                val auto by graph.autoBackup.state.collectAsStateWithLifecycle()
                Text(
                    if (auto.on) "Automatic backups go to ${auto.folder ?: "your folder"} once a day." + (auto.problem?.let { " $it" } ?: "")
                    else "Your connections and chats live only on this phone. An encrypted backup takes them to a new one.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (auto.problem != null) p.attention else p.inkMuted,
                )
                Row {
                    TextButton(onClick = { nav.go(BackupKey) }) { Text("Back up") }
                    TextButton(onClick = { nav.go(RestoreKey) }) { Text("Restore") }
                }
            }

            Section("Privacy") {
                Text(
                    "SlopBuddy talks only to the servers you add. No analytics, no crash reports, no Google services. " +
                        "Keys are encrypted with this phone's hardware keystore, open only while the phone is unlocked, " +
                        "and are left out of Android's backups and device transfers. Chat history lives only on this phone, " +
                        "protected by its own encryption. The only way either leaves is a backup you make, encrypted with your passphrase.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.inkMuted,
                )
            }

            Section("About") {
                val context = LocalContext.current
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SirSlopALot(44.dp)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("SlopBuddy ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleSmall, color = p.ink)
                        Text("With Sir SlopALot, your buddy.", style = MaterialTheme.typography.bodySmall, color = p.inkMuted)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(Legal.COPYRIGHT, style = MaterialTheme.typography.bodySmall, color = p.inkMuted)
                Text(
                    "Free software under the GNU AGPL 3.0 or later, with NO WARRANTY. " +
                        "Licenses lists everything SlopBuddy is built with.",
                    style = MaterialTheme.typography.bodySmall,
                    color = p.inkMuted,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { nav.go(LicensesKey) }) { Text("Licenses") }
                    TextButton(onClick = { openOwnLink(context, Legal.SOURCE_URL) }) { Text("Source code") }
                }
            }
        }
    }

    forgetting?.let { agent ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            title = { Text("Forget ${agent.name}?") },
            text = { Text("Its key is erased from this phone. Its sessions stay on its own server; connect it again to see them.") },
            confirmButton = {
                TextButton(onClick = {
                    forgetting = null
                    scope.launch { problem = if (graph.removeAgent(agent.id)) null else notRemoved(agent.name) }
                }) { Text("Forget", color = p.attention) }
            },
            dismissButton = { TextButton(onClick = { forgetting = null }) { Text("Cancel") } },
        )
    }
    removing?.let { server ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${server.name}?") },
            text = { Text("Its key is erased from this phone. Chats with it stay readable here; pick another model in one to continue it.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    scope.launch { problem = if (graph.removeServer(server.id)) null else notRemoved(server.name) }
                }) { Text("Remove", color = p.attention) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

private fun notRemoved(name: String) = "This phone couldn't remove $name. Is its storage full?"

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = Slop.palette.inkFaint)
        content()
    }
}
