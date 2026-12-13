// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/**
 * A superellipse ("squircle"): the shape of everything that belongs to an
 * agent. Chats use circles and pills. The difference is felt, not read
 * (decision 11).
 */
@Immutable
class Squircle(private val exponent: Double = 4.2) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = Path()
        val a = size.width / 2f
        val b = size.height / 2f
        val steps = 96
        for (i in 0..steps) {
            val t = 2 * Math.PI * i / steps
            val c = cos(t)
            val s = sin(t)
            val x = a + a * sign(c) * abs(c).pow(2 / exponent)
            val y = b + b * sign(s) * abs(s).pow(2 / exponent)
            if (i == 0) path.moveTo(x.toFloat(), y.toFloat()) else path.lineTo(x.toFloat(), y.toFloat())
        }
        path.close()
        return Outline.Generic(path)
    }

    override fun equals(other: Any?) = other is Squircle && other.exponent == exponent
    override fun hashCode() = exponent.hashCode()
}

object SlopShapes {
    val portrait = Squircle()
    /** Agent containers: generous but not round. */
    val agentCard = RoundedCornerShape(22.dp)
    val agentInput = RoundedCornerShape(20.dp)
    /** Your own words in an agent session. */
    val yourTurn = RoundedCornerShape(topStart = 20.dp, topEnd = 6.dp, bottomStart = 20.dp, bottomEnd = 20.dp)
    val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val code = RoundedCornerShape(12.dp)
    val pill = RoundedCornerShape(percent = 50)
    /** Chats are round (decision 23): your messages are soft, evenly rounded bubbles. */
    val chatBubble = RoundedCornerShape(24.dp)
    val chatInput = RoundedCornerShape(28.dp)
}
