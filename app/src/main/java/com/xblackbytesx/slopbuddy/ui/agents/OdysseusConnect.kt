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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.agents.describe
import com.xblackbytesx.slopbuddy.data.SignIn
import com.xblackbytesx.slopbuddy.protocol.WireError
import com.xblackbytesx.slopbuddy.protocol.odysseus.OdysseusAgent
import com.xblackbytesx.slopbuddy.protocol.odysseus.OdysseusClient
import com.xblackbytesx.slopbuddy.protocol.odysseus.OdysseusCredential
import com.xblackbytesx.slopbuddy.security.SecretUnavailable
import com.xblackbytesx.slopbuddy.ui.LocalNav
import com.xblackbytesx.slopbuddy.ui.common.FormField
import com.xblackbytesx.slopbuddy.ui.common.SecretField
import com.xblackbytesx.slopbuddy.ui.common.TopBar
import com.xblackbytesx.slopbuddy.ui.common.rememberLocalNetworkGate
import com.xblackbytesx.slopbuddy.ui.common.rememberSecretState
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.SlopShapes
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** What is typed to connect an Odysseus agent, in one of its two ways (decision 43). */
class OdysseusForm(
    signingIn: MutableState<Boolean>,
    val username: TextFieldState,
    val password: TextFieldState,
    val code: TextFieldState,
    val token: TextFieldState,
) {
    var signingIn by signingIn

    private fun TextFieldState.typed() = text.toString().trim()

    /** What is still needed, in words; null when it can be tried. */
    fun missing(): String? = when {
        signingIn && (username.typed().isEmpty() || password.text.isEmpty()) -> "Fill in your user name and password."
        !signingIn && token.typed().isEmpty() -> "Paste the token."
        !signingIn && !token.typed().startsWith("ody_") -> "That isn't an Odysseus API token. They start with ody_."
        else -> null
    }

    /** Spaces around a password can be part of it, so it goes as typed. */
    suspend fun connect(graph: AppGraph, url: HttpUrl): ConnectOutcome =
        if (signingIn) signInToOdysseus(graph, url, username.typed(), password.text.toString(), code.typed().filterNot { it == ' ' }.ifEmpty { null })
        else checkOdysseusToken(graph, url, token.typed())
}

@Composable
fun rememberOdysseusForm(signingIn: Boolean = true, username: String = ""): OdysseusForm {
    val way = rememberSaveable { mutableStateOf(signingIn) }
    val name = rememberTextFieldState(username)
    val password = rememberSecretState("password")
    val code = rememberSecretState("code")
    val token = rememberSecretState("token")
    return remember(way, name, password, code, token) { OdysseusForm(way, name, password, code, token) }
}

private const val NOT_ODYSSEUS = "Nothing that looks like Odysseus lives at that address. Use the address you open it at in a browser."

/** Without approvals and run ids there is no safe way to work with it. */
private const val TOO_OLD = "This Odysseus is too old for SlopBuddy. Update it to ${OdysseusAgent.CHECKED_VERSION} or newer, then connect again."

/** Before anything secret is sent: it is an Odysseus, and it wants to know who you are. null when all is well. */
private suspend fun refusal(graph: AppGraph, url: HttpUrl): String? {
    val status = OdysseusClient(url, null, graph.http).authStatus()
    return when (status.authEnabled) {
        true -> null
        null -> if (status.configured == null) NOT_ODYSSEUS else TOO_OLD
        false -> "This Odysseus lets anyone in without signing in, so anyone who can reach it can use it. Turn sign-in on (AUTH_ENABLED=true), restart it, and connect again."
    }
}

private suspend fun checked(block: suspend () -> ConnectOutcome): ConnectOutcome = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: WireError.NotFound) {
    ConnectOutcome.Refused(NOT_ODYSSEUS)
} catch (e: WireError.Protocol) {
    ConnectOutcome.Refused(NOT_ODYSSEUS)
} catch (e: Exception) {
    ConnectOutcome.Refused(describe(e))
}

suspend fun signInToOdysseus(graph: AppGraph, url: HttpUrl, username: String, password: String, code: String?): ConnectOutcome = checked {
    refusal(graph, url)?.let { return@checked ConnectOutcome.Refused(it) }
    val signedIn = try {
        OdysseusClient(url, null, graph.http).signIn(username, password, code)
    } catch (e: WireError.Unauthorized) {
        // One answer for all three, on purpose: Odysseus doesn't say which.
        return@checked ConnectOutcome.Refused("Odysseus didn't accept that. Check the user name, the password and the two-step code.")
    } catch (e: WireError.Server) {
        return@checked ConnectOutcome.Refused(if (e.status == 429) "Too many tries. Wait a few minutes and try again." else describe(e))
    }
    val info = OdysseusClient(url, OdysseusCredential.SignIn(signedIn.session), graph.http).info()
    ConnectOutcome.Ok(signedIn.session, SignIn(info.owner ?: username, signedIn.until ?: (System.currentTimeMillis() + TimeUnit.DAYS.toMillis(7))))
}

suspend fun checkOdysseusToken(graph: AppGraph, url: HttpUrl, token: String): ConnectOutcome = checked {
    refusal(graph, url)?.let { return@checked ConnectOutcome.Refused(it) }
    try {
        OdysseusClient(url, OdysseusCredential.Token(token), graph.http).info()
        ConnectOutcome.Ok(token)
    } catch (e: WireError.Unauthorized) {
        ConnectOutcome.Refused("Odysseus refused the token. It may have been revoked.")
    } catch (e: WireError.Server) {
        ConnectOutcome.Refused(if (e.status == 403) "This token isn't allowed to chat. Make one with the chat scope." else describe(e))
    }
}

/** The two ways to connect, and what each of them means, before you choose. */
@Composable
fun OdysseusFields(form: OdysseusForm, enabled: Boolean) {
    val p = Slop.palette
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(form.signingIn, { form.signingIn = true }, SegmentedButtonDefaults.itemShape(0, 2), enabled = enabled) { Text("Sign in") }
            SegmentedButton(!form.signingIn, { form.signingIn = false }, SegmentedButtonDefaults.itemShape(1, 2), enabled = enabled) { Text("API token") }
        }
        Text(
            if (form.signingIn) {
                "The full agent: everything your account can do, and it asks you before anything risky. You sign in again every week."
            } else {
                "A limited agent: chat, web search, notes and research, until you revoke the token. Odysseus doesn't let a token approve actions or use mail, calendar, files or scheduled tasks."
            },
            style = MaterialTheme.typography.bodySmall, color = p.inkMuted,
        )
        if (form.signingIn) {
            FormField(form.username, "User name", placeholder = "The one you use in Odysseus", shape = SlopShapes.agentInput)
            SecretField(form.password, "Password", "password", "Used once to sign in, and never saved.", SlopShapes.agentInput)
            FormField(
                form.code, "Two-step code", placeholder = "123456", shape = SlopShapes.agentInput, ime = ImeAction.Done,
                keyboard = KeyboardType.Ascii, supporting = "Only if your account uses one.",
            )
        } else {
            SecretField(form.token, "Token", "token", "Starts with ody_. An admin makes one in Odysseus's settings. It stays encrypted on this phone.", SlopShapes.agentInput)
        }
    }
}

/** Signing in again, or switching between a sign-in and a token. The agent and its sessions stay the same. */
@Composable
fun ReconnectScreen(graph: AppGraph, agentId: String) {
    val agents by graph.hub.agents.collectAsStateWithLifecycle()
    val agent = agents?.firstOrNull { it.id == agentId } ?: return
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val localNetwork = rememberLocalNetworkGate()
    val form = rememberOdysseusForm(signingIn = agent.signIn != null, username = agent.signIn?.username.orEmpty())
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val p = Slop.palette

    fun connect() {
        form.missing()?.let { error = it; return }
        busy = true
        error = null
        scope.launch {
            try {
                val url = agent.baseUrl.toHttpUrl()
                if (!localNetwork.allow(url.host)) {
                    error = "This agent is on your local network or VPN. SlopBuddy needs the local network permission to reach it."
                    return@launch
                }
                when (val outcome = form.connect(graph, url)) {
                    is ConnectOutcome.Refused -> error = outcome.message
                    is ConnectOutcome.Ok -> {
                        graph.reconnectAgent(agentId, outcome.key, outcome.signIn)
                        nav.back()
                    }
                }
            } catch (e: SecretUnavailable) {
                error = "This phone couldn't lock the sign-in away. Unlock it and try again."
            } catch (e: IOException) {
                error = "This phone couldn't save the change. Is its storage full?"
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
            Text("Connect ${agent.name}", style = MaterialTheme.typography.headlineMedium, color = p.ink)
            Text(
                "To ${agent.baseUrl.toHttpUrl().host}. Use the same account to keep the same sessions.",
                style = MaterialTheme.typography.bodyMedium, color = p.inkMuted,
            )
            OdysseusFields(form, enabled = !busy)
            AnimatedVisibility(error != null) {
                Text(error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = p.attention)
            }
        }
        Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.End) {
            Button(onClick = ::connect, enabled = !busy, shape = SlopShapes.agentInput) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Slop.space.onAccent)
                    Spacer(Modifier.width(10.dp))
                    Text("Checking")
                } else {
                    Text(if (form.signingIn) "Sign in" else "Connect")
                }
            }
        }
    }
}
