// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.common

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.xblackbytesx.slopbuddy.data.LocalNetwork
import kotlinx.coroutines.CompletableDeferred

/**
 * Asks for Android 17's local network permission only when [host] is on
 * the local network or VPN, at the moment of connecting (decision 10).
 * Returns whether the server can be reached as far as permissions go.
 */
fun interface LocalNetworkGate {
    suspend fun allow(host: String): Boolean
}

@Composable
fun rememberLocalNetworkGate(): LocalNetworkGate {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pending?.complete(granted)
    }
    return remember(context, launcher) {
        LocalNetworkGate { host ->
            if (LocalNetwork.granted(context) || !LocalNetwork.isLocal(host)) return@LocalNetworkGate true
            val wait = CompletableDeferred<Boolean>()
            pending = wait
            launcher.launch(LocalNetwork.PERMISSION)
            wait.await()
        }
    }
}
