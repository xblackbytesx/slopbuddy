// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.data

import android.content.Context
import android.content.pm.PackageManager
import com.xblackbytesx.slopbuddy.protocol.AddressPolicy
import java.net.InetAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android 17 asks apps for ACCESS_LOCAL_NETWORK before they may reach a
 * private address; without it the connection silently times out. Asked for
 * only when an agent's address actually resolves to one (decision 9).
 */
object LocalNetwork {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    fun granted(context: Context): Boolean =
        context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** True when [host] is, or resolves to, a local or VPN address. */
    suspend fun isLocal(host: String): Boolean {
        if (AddressPolicy.isLocalHost(host)) return true
        // A name lookup can't be interrupted, so it runs on its own and only the wait for it ends.
        val lookup = CoroutineScope(Dispatchers.IO).async {
            runCatching { InetAddress.getAllByName(host).any(AddressPolicy::isLocalAddress) }.getOrDefault(false)
        }
        return withTimeoutOrNull(4_000) { lookup.await() } ?: false
    }
}
