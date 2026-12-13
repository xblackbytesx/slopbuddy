// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** The two spaces of the app (decision 11). */
enum class Space { AGENTS, CHATS }

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** The current space's accent, animated when the space changes. */
@Immutable
data class SpaceColors(val accent: Color, val accentSoft: Color, val onAccent: Color, val tint: Color)

val LocalPalette = staticCompositionLocalOf { PaperPalette }
val LocalSpaceColors = staticCompositionLocalOf {
    SpaceColors(PaperPalette.agent, PaperPalette.agentSoft, PaperPalette.onAgent, PaperPalette.agentTint)
}

object Slop {
    val palette: Palette @Composable get() = LocalPalette.current
    val space: SpaceColors @Composable get() = LocalSpaceColors.current
}

@Composable
fun SlopBuddyTheme(mode: ThemeMode = ThemeMode.SYSTEM, trueBlack: Boolean = false, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    // True black applies whenever the theme is dark, also when it follows the phone (decision 30).
    val p = when {
        !dark -> PaperPalette
        trueBlack -> BlackPalette
        else -> InkPalette
    }
    val scheme = if (dark) {
        darkColorScheme(
            primary = p.agent, onPrimary = p.onAgent, primaryContainer = p.agentSoft, onPrimaryContainer = p.ink,
            secondary = p.chat, onSecondary = p.onChat, secondaryContainer = p.chatSoft, onSecondaryContainer = p.ink,
            background = p.background, onBackground = p.ink, surface = p.surface, onSurface = p.ink,
            surfaceVariant = p.sunken, onSurfaceVariant = p.inkMuted, surfaceContainerLowest = p.sunken,
            surfaceContainerLow = p.surface, surfaceContainer = p.surface, surfaceContainerHigh = p.raised,
            surfaceContainerHighest = p.raised, outline = p.outline, outlineVariant = p.outline,
            error = p.attention, onError = p.onAgent, errorContainer = p.attentionSoft, onErrorContainer = p.ink,
            scrim = Color.Black,
        )
    } else {
        lightColorScheme(
            primary = p.agent, onPrimary = p.onAgent, primaryContainer = p.agentSoft, onPrimaryContainer = p.ink,
            secondary = p.chat, onSecondary = p.onChat, secondaryContainer = p.chatSoft, onSecondaryContainer = p.ink,
            background = p.background, onBackground = p.ink, surface = p.surface, onSurface = p.ink,
            surfaceVariant = p.sunken, onSurfaceVariant = p.inkMuted, surfaceContainerLowest = p.raised,
            surfaceContainerLow = p.surface, surfaceContainer = p.surface, surfaceContainerHigh = p.raised,
            surfaceContainerHighest = p.raised, outline = p.outline, outlineVariant = p.outline,
            error = p.attention, onError = p.onAgent, errorContainer = p.attentionSoft, onErrorContainer = p.ink,
            scrim = Color.Black,
        )
    }
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme, typography = SlopTypography) {
            SpaceTheme(Space.AGENTS, content)
        }
    }
}

/**
 * Sets the accent for everything inside: brass for agents, slate for chats.
 * Changing [space] crossfades the colors with the same spring as the slide.
 */
@Composable
fun SpaceTheme(space: Space, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    val agents = space == Space.AGENTS
    val accent by animateColorAsState(if (agents) p.agent else p.chat, Motion.gentle(), label = "accent")
    val soft by animateColorAsState(if (agents) p.agentSoft else p.chatSoft, Motion.gentle(), label = "accentSoft")
    val on by animateColorAsState(if (agents) p.onAgent else p.onChat, Motion.gentle(), label = "onAccent")
    val tint by animateColorAsState(if (agents) p.agentTint else p.chatTint, Motion.gentle(), label = "tint")
    val colors = SpaceColors(accent, soft, on, tint)
    CompositionLocalProvider(LocalSpaceColors provides colors) {
        MaterialTheme(
            colorScheme = MaterialTheme.colorScheme.copy(primary = accent, onPrimary = on, primaryContainer = soft),
            typography = MaterialTheme.typography,
            content = content,
        )
    }
}
