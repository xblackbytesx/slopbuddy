// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xblackbytesx.slopbuddy.protocol.AddressPolicy
import com.xblackbytesx.slopbuddy.ui.theme.Slop

/** One line of the "connect an agent" and "add a server" forms. */
@Composable
fun FormField(
    state: TextFieldState,
    label: String,
    placeholder: String,
    shape: Shape,
    ime: ImeAction = ImeAction.Next,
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
        shape = shape,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** What is wrong with a typed address (decision 9); null while nothing is typed. */
fun addressProblem(reason: AddressPolicy.Reason): String? = when (reason) {
    AddressPolicy.Reason.EMPTY -> null
    AddressPolicy.Reason.CLEARTEXT_PUBLIC -> "Use https. Plain http is only allowed for local and VPN addresses."
    AddressPolicy.Reason.CREDENTIALS_IN_URL -> "Leave the user name and password out of the address."
    AddressPolicy.Reason.QUERY_OR_FRAGMENT -> "Just the address, without ? or #."
    AddressPolicy.Reason.MALFORMED -> "That doesn't look like an address."
}

/** A key or passphrase; [what] names it on the show and hide button. */
@Composable
fun SecretField(state: TextFieldState, label: String, what: String, supporting: String?, shape: Shape) {
    var show by remember { mutableStateOf(false) }
    OutlinedSecureTextField(
        state = state,
        label = { Text(label) },
        textObfuscationMode = if (show) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
        supportingText = supporting?.let { { Text(it) } },
        trailingIcon = {
            IconButton(onClick = { show = !show }) {
                Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, contentDescription = if (show) "Hide $what" else "Show $what")
            }
        },
        shape = shape,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * Text for a [SecretField] that stays in this screen's memory only. An
 * ordinary remembered field is written, readable, into the state Android
 * keeps for the app when it closes it (decision 42). Two secrets on one
 * screen each need their own [name].
 */
@Composable
fun rememberSecretState(name: String = "key"): TextFieldState = viewModel(key = "secret:$name") { SecretHolder() }.state

private class SecretHolder : ViewModel() {
    val state = TextFieldState()
    override fun onCleared() = state.clearText()
}
