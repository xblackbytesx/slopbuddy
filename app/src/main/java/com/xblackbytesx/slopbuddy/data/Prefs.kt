// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.data

import android.content.Context
import com.xblackbytesx.slopbuddy.ui.theme.Space
import com.xblackbytesx.slopbuddy.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Small UI preferences. Nothing secret lives here. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    private val _theme = MutableStateFlow(enumOr(sp.getString(THEME, null), ThemeMode.SYSTEM))
    val theme: StateFlow<ThemeMode> = _theme.asStateFlow()

    private val _trueBlack = MutableStateFlow(sp.getBoolean(TRUE_BLACK, false))
    /** Pure black instead of ink whenever the theme is dark (decision 30). */
    val trueBlack: StateFlow<Boolean> = _trueBlack.asStateFlow()

    fun setTrueBlack(on: Boolean) {
        sp.edit().putBoolean(TRUE_BLACK, on).apply()
        _trueBlack.value = on
    }

    var lastSpace: Space
        get() = enumOr(sp.getString(SPACE, null), Space.AGENTS)
        set(value) = sp.edit().putString(SPACE, value.name).apply()

    /** The model the last new chat used, offered first for the next one. Ids only, no content. */
    var lastChat: LastChat?
        get() {
            val server = sp.getString(CHAT_SERVER, null) ?: return null
            val model = sp.getString(CHAT_MODEL, null) ?: return null
            val ctx = sp.getInt(CHAT_CONTEXT, -1).takeIf { it > 0 }
            return LastChat(server, model, sp.getString(CHAT_TITLE, null), ctx)
        }
        set(value) {
            sp.edit().apply {
                if (value == null) {
                    remove(CHAT_SERVER); remove(CHAT_MODEL); remove(CHAT_TITLE); remove(CHAT_CONTEXT)
                } else {
                    putString(CHAT_SERVER, value.serverId)
                    putString(CHAT_MODEL, value.model)
                    putString(CHAT_TITLE, value.title)
                    putInt(CHAT_CONTEXT, value.contextLength ?: -1)
                }
            }.apply()
        }

    /** Whether SlopBuddy already asked for notifications once (decision 28). */
    var notificationsAsked: Boolean
        get() = sp.getBoolean(NOTIFY_ASKED, false)
        set(value) = sp.edit().putBoolean(NOTIFY_ASKED, value).apply()

    fun setTheme(mode: ThemeMode) {
        sp.edit().putString(THEME, mode.name).apply()
        _theme.value = mode
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: default

    private companion object {
        const val THEME = "theme"
        const val SPACE = "space"
        const val NOTIFY_ASKED = "notify.asked"
        const val TRUE_BLACK = "theme.trueBlack"
        const val CHAT_SERVER = "chat.server"
        const val CHAT_MODEL = "chat.model"
        const val CHAT_TITLE = "chat.modelTitle"
        const val CHAT_CONTEXT = "chat.context"
    }
}

data class LastChat(val serverId: String, val model: String, val title: String?, val contextLength: Int?)
