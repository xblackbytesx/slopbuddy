// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.agents

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.agents.describe
import com.xblackbytesx.slopbuddy.protocol.AddressPolicy
import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.hermes.HermesClient
import com.xblackbytesx.slopbuddy.protocol.hermes.HermesEndpoint
import com.xblackbytesx.slopbuddy.ui.AgentKey
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.common.SirSlopALot
import com.xblackbytesx.slopbuddy.ui.common.rememberLocalNetworkGate
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import kotlinx.coroutines.launch

/** What the connect check found. */
sealed interface ConnectOutcome {
    data class Ok(val version: String?, val model: String?) : ConnectOutcome
    data class Refused(val message: String) : ConnectOutcome
}

/**
 * Checks an agent before anything is saved (decision 9): Hermes answers,
 * the key works, Hermes itself requires a key, and it has the API this app
 * needs. An agent that accepts requests without a key is refused, because
 * anyone who can reach it can run commands on its machine.
 */
suspend fun checkAgent(graph: AppGraph, url: okhttp3.HttpUrl, key: String, profile: String?): ConnectOutcome {
    val client = HermesClient(HermesEndpoint(url, key, profile), graph.http)
    return try {
        val health = client.health()
        if (health.platform != null && health.platform != "hermes-agent") {
            return ConnectOutcome.Refused("That server answered, but it isn't Hermes (it says ${health.platform}).")
        }
        val caps = client.capabilities()
        when {
            caps.auth?.required == false -> ConnectOutcome.Refused(
                "This Hermes accepts requests without a key, so anyone who can reach it can run commands on its machine. " +
                    "Set API_SERVER_KEY in its .env, restart it, and connect again.",
            )
            caps.missingForSlopBuddy.isNotEmpty() -> ConnectOutcome.Refused(
                "This Hermes is too old for SlopBuddy (missing ${caps.missingForSlopBuddy.joinToString()}). Update Hermes to 1.0 or newer.",
            )
            else -> ConnectOutcome.Ok(health.version, caps.model)
        }
    } catch (e: WireError.NotFound) {
        ConnectOutcome.Refused("Nothing that looks like Hermes's API lives at that address. Use the API address (port 8642 behind your proxy), not the dashboard.")
    } catch (e: WireError.Unauthorized) {
        ConnectOutcome.Refused("Hermes refused the key. It's API_SERVER_KEY in Hermes's .env.")
    } catch (e: Exception) {
        ConnectOutcome.Refused(describe(e))
    }
}

@Composable
fun AddAgentScreen(graph: AppGraph) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val name = rememberTextFieldState()
    val address = rememberTextFieldState()
    val key = rememberTextFieldState()
    val profile = rememberTextFieldState()
    var showKey by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val localNetwork = rememberLocalNetworkGate()

    val parsed = AddressPolicy.parse(address.text.toString())
    val p = Slop.palette

    fun connect() {
        val url = (parsed as? AddressPolicy.Result.Ok)?.url ?: return
        val apiKey = key.text.toString().trim()
        val displayName = name.text.toString().trim().ifEmpty { "Sir SlopALot" }
        val prof = profile.text.toString().trim().ifEmpty { null }
        if (apiKey.isEmpty()) { error = "Paste the agent's key."; return }
        busy = true
        error = null
        scope.launch {
            try {
                if (!localNetwork.allow(url.host)) {
                    error = "This agent is on your local network or VPN. SlopBuddy needs the local network permission to reach it."
                    return@launch
                }
                when (val outcome = checkAgent(graph, url, apiKey, prof)) {
                    is ConnectOutcome.Refused -> error = outcome.message
                    is ConnectOutcome.Ok -> {
                        val agent = graph.agents.add(displayName, url.toString().trimEnd('/'), prof, apiKey)
                        nav.replace(AgentKey(agent.id))
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
        TopBar(title = null)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Connect an agent", style = MaterialTheme.typography.headlineMedium, color = p.ink)
                    Spacer(Modifier.height(6.dp))
                    Text("A Hermes agent you run yourself.", style = MaterialTheme.typography.bodyMedium, color = p.inkMuted)
                }
                SirSlopALot(56.dp)
            }
            Field(name, "Name", placeholder = "Sir SlopALot", ImeAction.Next)
            Field(
                address, "Address", placeholder = "hermes-api.example.org", ImeAction.Next, KeyboardType.Uri,
                supporting = when (val r = parsed) {
                    is AddressPolicy.Result.Ok ->
                        if (r.cleartext) "Plain http is only allowed on your own network or VPN. The key travels unencrypted there." else null
                    is AddressPolicy.Result.Rejected -> when (r.reason) {
                        AddressPolicy.Reason.EMPTY -> null
                        AddressPolicy.Reason.CLEARTEXT_PUBLIC -> "Use https. Plain http is only allowed for local and VPN addresses."
                        AddressPolicy.Reason.CREDENTIALS_IN_URL -> "Leave the user name and password out of the address."
                        AddressPolicy.Reason.QUERY_OR_FRAGMENT -> "Just the address, without ? or #."
                        AddressPolicy.Reason.MALFORMED -> "That doesn't look like an address."
                    }
                },
                isError = parsed is AddressPolicy.Result.Rejected && parsed.reason != AddressPolicy.Reason.EMPTY,
            )
            OutlinedSecureTextField(
                state = key,
                label = { Text("Key") },
                textObfuscationMode = if (showKey) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                supportingText = { Text("API_SERVER_KEY from Hermes's .env. It stays encrypted on this phone.") },
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, contentDescription = if (showKey) "Hide key" else "Show key")
                    }
                },
                shape = SlopShapes.agentInput,
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Fewer options" else "More options") }
            AnimatedVisibility(advanced) {
                Field(profile, "Hermes profile", placeholder = "default", ImeAction.Done, supporting = "Only for a Hermes that serves several profiles under /p/<profile>.")
            }
            AnimatedVisibility(error != null) {
                Text(error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = p.attention)
            }
        }
        Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.End) {
            Button(
                onClick = ::connect,
                enabled = !busy && parsed is AddressPolicy.Result.Ok,
                shape = SlopShapes.agentInput,
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Slop.space.onAccent)
                    Spacer(Modifier.width(10.dp))
                    Text("Checking")
                } else {
                    Text("Connect")
                }
            }
        }
    }
}

@Composable
private fun Field(
    state: TextFieldState,
    label: String,
    placeholder: String,
    ime: ImeAction,
    keyboard: KeyboardType = KeyboardType.Text,
    supporting: String? = null,
    isError: Boolean = false,
) {
    OutlinedTextField(
        state = state,
        label = { Text(label) },
        placeholder = { Text(placeholder, color = Slop.palette.inkFaint) },
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(imeAction = ime, keyboardType = keyboard, autoCorrectEnabled = false),
        supportingText = supporting?.let { { Text(it) } },
        isError = isError,
        shape = SlopShapes.agentInput,
        modifier = Modifier.fillMaxWidth(),
    )
}
