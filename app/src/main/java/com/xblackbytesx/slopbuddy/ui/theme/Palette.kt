// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * SlopBuddy's own colors (decision 12): warm paper by day, soft ink by
 * night, or true black for OLED screens (decision 30), never the wallpaper's. Agents are brass (warm), chats are slate
 * (cool); the two spaces are told apart by temperature and shape before
 * any word is read (decision 11).
 */
@Immutable
data class Palette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val raised: Color,
    val sunken: Color,
    val ink: Color,
    val inkMuted: Color,
    val inkFaint: Color,
    val outline: Color,
    val agent: Color,
    val agentSoft: Color,
    val onAgent: Color,
    val chat: Color,
    val chatSoft: Color,
    val onChat: Color,
    val attention: Color,
    val attentionSoft: Color,
    val success: Color,
    /** The space tints: agents' paper leans warm, chats' leans cool. */
    val agentTint: Color,
    val chatTint: Color,
    /** Portrait hues for agents: all earthy, so they read as one family. */
    val portraits: List<Color>,
)

val PaperPalette = Palette(
    isDark = false,
    background = Color(0xFFF5F0E8),
    surface = Color(0xFFFBF8F2),
    raised = Color(0xFFFFFFFF),
    sunken = Color(0xFFEDE6DB),
    ink = Color(0xFF211D18),
    inkMuted = Color(0xFF6B6258),
    inkFaint = Color(0xFF9C9285),
    outline = Color(0xFFE2D9CC),
    agent = Color(0xFF94661D),
    agentSoft = Color(0xFFF1E3C8),
    onAgent = Color(0xFFFFFFFF),
    chat = Color(0xFF3E5C84),
    chatSoft = Color(0xFFDDE5F0),
    onChat = Color(0xFFFFFFFF),
    attention = Color(0xFFB14B35),
    attentionSoft = Color(0xFFF6DED6),
    success = Color(0xFF4A7750),
    agentTint = Color(0xFFF6EFE4),
    chatTint = Color(0xFFF1F0EC),
    portraits = listOf(
        Color(0xFF94661D), Color(0xFFA2543E), Color(0xFF5E7A4F),
        Color(0xFF7A5A7E), Color(0xFF3F6E6B), Color(0xFF8A6A4A),
    ),
)

val InkPalette = Palette(
    isDark = true,
    background = Color(0xFF141311),
    surface = Color(0xFF1C1A17),
    raised = Color(0xFF25221E),
    sunken = Color(0xFF0F0E0C),
    ink = Color(0xFFEEE7DC),
    inkMuted = Color(0xFFA89F93),
    inkFaint = Color(0xFF746C62),
    outline = Color(0xFF2F2B26),
    agent = Color(0xFFD7A55A),
    agentSoft = Color(0xFF3A2E1C),
    onAgent = Color(0xFF1A1408),
    chat = Color(0xFF93AED6),
    chatSoft = Color(0xFF222C3A),
    onChat = Color(0xFF0E1726),
    attention = Color(0xFFE08066),
    attentionSoft = Color(0xFF3D231C),
    success = Color(0xFF8DBB8F),
    agentTint = Color(0xFF161411),
    chatTint = Color(0xFF131416),
    portraits = listOf(
        Color(0xFFD7A55A), Color(0xFFDB8A70), Color(0xFF9DBB8A),
        Color(0xFFBC9AC0), Color(0xFF86BDB8), Color(0xFFC9A57F),
    ),
)

/**
 * True black (decision 30): the ink palette for OLED screens. Everything
 * behind the content is #000, so unlit pixels stay off. What you touch
 * (cards, inputs, bubbles) keeps a near-black warm grey and a firmer
 * outline, so it still has edges. Text is a touch dimmer than ink, because
 * full white on black smears on OLED; the soft accent fills are darker so
 * they don't glow. Brass and slate stay as bright as in ink.
 */
val BlackPalette = InkPalette.copy(
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    raised = Color(0xFF151412),
    sunken = Color(0xFF000000),
    ink = Color(0xFFE6DFD4),
    inkMuted = Color(0xFFA39A8E),
    inkFaint = Color(0xFF7D756A),
    outline = Color(0xFF2A2723),
    agentSoft = Color(0xFF261E12),
    chatSoft = Color(0xFF141C27),
    attentionSoft = Color(0xFF2B1712),
    agentTint = Color(0xFF000000),
    chatTint = Color(0xFF000000),
)
