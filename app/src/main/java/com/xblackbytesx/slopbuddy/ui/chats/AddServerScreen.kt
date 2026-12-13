// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.chats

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
import androidx.compose.foundation.text.input.TextObfuscationMode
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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.chats.ChatHub
import com.xblackbytesx.slopbuddy.data.ServerKind
import com.xblackbytesx.slopbuddy.protocol.AddressPolicy
import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.openai.OpenAiClient
import com.xblackbytesx.slopbuddy.protocol.openai.OpenAiEndpoint
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.common.rememberLocalNetworkGate
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import kotlinx.coroutines.launch

/**
 * Adds a chat server (decision 20). The kind is chosen, not guessed; the
 * check lists the server's models with the key before anything is saved.
 */
@Composable
fun AddServerScreen(graph: AppGraph) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val gate = rememberLocalNetworkGate()
    val name = rememberTextFieldState()
    val address = rememberTextFieldState()
    val key = rememberTextFieldState()
    var kind by rememberSaveable { mutableStateOf(ServerKind.CONVERGE) }
    var showKey by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val parsed = AddressPolicy.parse(address.text.toString())
    val p = Slop.palette

    fun add() {
        val url = (parsed as? AddressPolicy.Result.Ok)?.url ?: return
        val apiKey = key.text.toString().trim().ifEmpty { null }
        val displayName = name.text.toString().trim().ifEmpty { url.host }
        busy = true
        error = null
        scope.launch {
            try {
                if (!gate.allow(url.host)) {
                    error = "This server is on your local network or VPN. SlopBuddy needs the local network permission to reach it."
                    return@launch
                }
                val models = try {
                    OpenAiClient(OpenAiEndpoint(url, apiKey), graph.http).models()
                } catch (e: WireError.NotFound) {
                    error = if (url.encodedPath.trimEnd('/').endsWith("/v1")) {
                        "Nothing that looks like an OpenAI API lives at that address."
                    } else {
                        "No model list at that address. Most servers want /v1 at the end, like https://converge.example.org/v1."
                    }
                    return@launch
                } catch (e: WireError.Unauthorized) {
                    error = if (apiKey == null) "This server wants a key." else "The server refused the key."
                    return@launch
                } catch (e: Exception) {
                    error = ChatHub.describeChat(e)
                    return@launch
                }
                if (models.isEmpty()) {
                    error = "The server answered, but offers no models to this key."
                    return@launch
                }
                graph.servers.add(displayName, kind, url.toString().trimEnd('/'), apiKey)
                nav.back()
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
            Text("Add a server", style = MaterialTheme.typography.headlineMedium, color = p.ink)
            Text("Where your models live. Its chats stay on this phone.", style = MaterialTheme.typography.bodyMedium, color = p.inkMuted)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ServerKind.entries.forEachIndexed { i, k ->
                    SegmentedButton(
                        selected = kind == k,
                        onClick = { kind = k },
                        shape = SegmentedButtonDefaults.itemShape(i, ServerKind.entries.size),
                    ) { Text(if (k == ServerKind.CONVERGE) "Converge" else "OpenAI-compatible") }
                }
            }
            Text(
                if (kind == ServerKind.CONVERGE) "Personas come first, with their titles and descriptions."
                else "LiteLLM, llama.cpp, vLLM, Ollama, OpenRouter and others.",
                style = MaterialTheme.typography.bodySmall,
                color = p.inkMuted,
            )
            Field(name, "Name", if (kind == ServerKind.CONVERGE) "Converge" else "Home server", ImeAction.Next)
            Field(
                address, "API address", "https://converge.example.org/v1", ImeAction.Next, KeyboardType.Uri,
                supporting = when (val r = parsed) {
                    is AddressPolicy.Result.Ok ->
                        if (r.cleartext) "Plain http is only allowed on your own network or VPN." else "As the server's docs give it, /v1 included."
                    is AddressPolicy.Result.Rejected -> when (r.reason) {
                        AddressPolicy.Reason.EMPTY -> "As the server's docs give it, /v1 included."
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
                label = { Text("Key (optional)") },
                textObfuscationMode = if (showKey) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                supportingText = { Text("It stays encrypted on this phone. Leave empty for a server without keys.") },
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, contentDescription = if (showKey) "Hide key" else "Show key")
                    }
                },
                shape = SlopShapes.chatInput,
                modifier = Modifier.fillMaxWidth(),
            )
            AnimatedVisibility(error != null) {
                Text(error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = p.attention)
            }
        }
        Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.End) {
            Button(onClick = ::add, enabled = !busy && parsed is AddressPolicy.Result.Ok, shape = SlopShapes.pill) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Slop.space.onAccent)
                    Spacer(Modifier.width(10.dp))
                    Text("Checking")
                } else {
                    Text("Add")
                }
            }
        }
        Spacer(Modifier.height(0.dp))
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
        shape = SlopShapes.chatInput,
        modifier = Modifier.fillMaxWidth(),
    )
}
