// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.backup

import java.security.SecureRandom

/**
 * Backup passphrases (decision 39). SlopBuddy never stores one: lose it and
 * the backup can't be opened.
 *
 * A suggestion is [WORDS] words picked with [SecureRandom] from the EFF
 * large wordlist (7776 words, about 12.9 bits each, so about 77 bits).
 * A passphrase of your own needs at least [MIN_LENGTH] characters.
 */
object Passphrase {
    const val WORDS = 6
    const val MIN_LENGTH = 12

    fun suggest(words: List<String>, random: SecureRandom = SecureRandom()): String {
        require(words.size >= 7776) { "the full EFF list is needed for the promised strength" }
        return List(WORDS) { words[random.nextInt(words.size)] }.joinToString(" ")
    }

    fun acceptable(p: String): Boolean = p.trim().length >= MIN_LENGTH

    /** A plain hint, never a promise: length and variety only. */
    fun hint(p: String): String? {
        val t = p.trim()
        if (t.isEmpty()) return null
        if (t.length < MIN_LENGTH) return "At least $MIN_LENGTH characters."
        val words = t.split(Regex("\\s+")).size
        val kinds = listOf(t.any(Char::isLowerCase), t.any(Char::isUpperCase), t.any(Char::isDigit), t.any { !it.isLetterOrDigit() && !it.isWhitespace() }).count { it }
        return when {
            words >= 5 || t.length >= 24 -> "Strong."
            t.length >= 16 && kinds >= 2 -> "Good."
            else -> "Fine, but longer is better: a few random words work well."
        }
    }
}
