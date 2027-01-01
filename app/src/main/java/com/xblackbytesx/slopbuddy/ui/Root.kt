// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui

import android.app.Activity
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.ui.agents.AddAgentScreen
import com.xblackbytesx.slopbuddy.ui.agents.AgentScreen
import com.xblackbytesx.slopbuddy.ui.agents.JobsScreen
import com.xblackbytesx.slopbuddy.ui.agents.ReconnectScreen
import com.xblackbytesx.slopbuddy.ui.agents.SessionScreen
import com.xblackbytesx.slopbuddy.ui.chats.AddServerScreen
import com.xblackbytesx.slopbuddy.ui.chats.ChatScreen
import com.xblackbytesx.slopbuddy.ui.home.HomeScreen
import com.xblackbytesx.slopbuddy.ui.settings.BackupScreen
import com.xblackbytesx.slopbuddy.ui.settings.LicenseTextScreen
import com.xblackbytesx.slopbuddy.ui.settings.LicensesScreen
import com.xblackbytesx.slopbuddy.ui.settings.RestoreScreen
import com.xblackbytesx.slopbuddy.ui.settings.SettingsScreen
import com.xblackbytesx.slopbuddy.ui.share.ShareScreen
import com.xblackbytesx.slopbuddy.ui.theme.Motion
import com.xblackbytesx.slopbuddy.ui.theme.Slop
import com.xblackbytesx.slopbuddy.ui.theme.Space
import com.xblackbytesx.slopbuddy.ui.theme.SpaceTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.Serializable

// Screens (decision 16). The back stack is plain state: predictive back,
// process death and deep links all come from Navigation 3 for free.
@Serializable data object HomeKey : NavKey
@Serializable data object AddAgentKey : NavKey
@Serializable data object SettingsKey : NavKey
@Serializable data object LicensesKey : NavKey
@Serializable data class LicenseTextKey(val license: String) : NavKey
@Serializable data class AgentKey(val agentId: String) : NavKey
/** Signing in again, or connecting another way (decision 43). */
@Serializable data class ReconnectKey(val agentId: String) : NavKey
@Serializable data class JobsKey(val agentId: String) : NavKey
/**
 * [sessionId] null: a new session, created on the first message.
 * [draftId]: a share to put in the message box (decision 36).
 */
@Serializable data class SessionKey(val agentId: String, val sessionId: String?, val draftId: String? = null) : NavKey
@Serializable data object AddServerKey : NavKey
/** Backups and restore (decision 39). */
@Serializable data object BackupKey : NavKey
@Serializable data object RestoreKey : NavKey
/** [chatId] null: a new chat, saved on the first message. [draftId] as in [SessionKey]. */
@Serializable data class ChatKey(val chatId: String?, val draftId: String? = null) : NavKey
/** "Send to…": where a share from another app goes (decision 36). */
@Serializable data class ShareKey(val draftId: String) : NavKey

/** Navigation for screens, without handing them the back stack. */
class Nav(private val stack: MutableList<NavKey>) {
    fun go(key: NavKey) { stack.add(key) }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    /** Replaces the top screen (a new session becoming a saved one keeps one back step). */
    fun replace(key: NavKey) { if (stack.isNotEmpty()) stack[stack.lastIndex] = key else stack.add(key) }
    /** Replaces the top screen with [keys], so back walks through them ("Send to…" leaving itself). */
    fun replaceWith(vararg keys: NavKey) { if (stack.size > 1) stack.removeAt(stack.lastIndex); stack.addAll(keys) }
}

val LocalNav = staticCompositionLocalOf<Nav> { error("no Nav") }

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SlopBuddyRoot(graph: AppGraph, start: List<NavKey> = listOf(HomeKey), opens: Flow<List<NavKey>> = emptyFlow()) {
    SystemBars()
    val stack = rememberNavBackStack(*start.toTypedArray())
    val nav = remember(stack) { Nav(stack) }
    // Screens to open in this window: from a notification tap, or a share sent to it.
    LaunchedEffect(stack) {
        opens.collect { keys ->
            stack.clear()
            stack.addAll(keys)
        }
    }
    SharedTransitionLayout(Modifier.fillMaxSize().background(Slop.palette.background)) {
        CompositionLocalProvider(LocalNav provides nav, LocalSharedScope provides this) {
            NavDisplay(
                backStack = stack,
                onBack = { nav.back() },
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
                sharedTransitionScope = this,
                // Deeper screens come from the right; going back reverses it. The
                // old screen moves a little less than the new one, so depth reads.
                transitionSpec = {
                    (slideInHorizontally(Motion.slide) { it / 3 } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(Motion.slide) { -it / 8 } + fadeOut(tween(160)))
                },
                popTransitionSpec = {
                    (slideInHorizontally(Motion.slide) { -it / 8 } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(Motion.slide) { it / 3 } + fadeOut(tween(160)))
                },
                predictivePopTransitionSpec = {
                    (slideInHorizontally(Motion.slide) { -it / 8 } + fadeIn(tween(220))) togetherWith
                        (scaleOut(targetScale = 0.92f) + fadeOut(tween(200)))
                },
                entryProvider = entryProvider {
                    entry<HomeKey> { HomeScreen(graph) }
                    entry<AddAgentKey> { AddAgentScreen(graph) }
                    entry<SettingsKey> { SettingsScreen(graph) }
                    entry<LicensesKey> { LicensesScreen() }
                    entry<LicenseTextKey> { key -> LicenseTextScreen(key.license) }
                    entry<BackupKey> { BackupScreen(graph) }
                    entry<RestoreKey> { RestoreScreen(graph) }
                    entry<AgentKey> { key -> AgentScreen(graph, key.agentId) }
                    entry<ReconnectKey> { key -> ReconnectScreen(graph, key.agentId) }
                    entry<JobsKey> { key -> JobsScreen(graph, key.agentId) }
                    entry<SessionKey> { key -> SessionScreen(graph, key.agentId, key.sessionId, key.draftId) }
                    entry<ShareKey> { key -> ShareScreen(graph, key.draftId) }
                    // Chat screens carry the Chats accent: slate, not brass (decision 11).
                    entry<AddServerKey> { SpaceTheme(Space.CHATS) { AddServerScreen(graph) } }
                    entry<ChatKey> { key -> SpaceTheme(Space.CHATS) { ChatScreen(graph, key.chatId, key.draftId) } }
                },
            )
        }
    }
}

/** Status and navigation bar icons follow SlopBuddy's theme, not only the system's. */
@Composable
private fun SystemBars() {
    val view = LocalView.current
    val dark = Slop.palette.isDark
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
}
