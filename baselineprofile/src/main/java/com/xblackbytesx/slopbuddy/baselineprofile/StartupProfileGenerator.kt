// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold start plus the paths that must never stutter: the space switch
 * morphing both ways and, when an agent is connected on the test phone,
 * opening it and flinging its session list. Needs no server: with no agent
 * it profiles the empty state and the switch.
 */
@RunWith(AndroidJUnit4::class)
class StartupProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()

    @Test
    fun generate() {
        val pkg = InstrumentationRegistry.getArguments().getString("targetAppId") ?: "com.xblackbytesx.slopbuddy"
        rule.collect(packageName = pkg, includeInStartupProfile = true) {
            pressHome()
            startActivityAndWait()
            device.waitForIdle()
            repeat(2) {
                device.findObject(By.text("Chats"))?.click()
                device.waitForIdle(400)
                device.findObject(By.text("Agents"))?.click()
                device.waitForIdle(400)
            }
            // The first agent card sits near the top; in the empty state this taps blank paper.
            val w = device.displayWidth
            val h = device.displayHeight
            device.click(w / 2, (h * 0.19).toInt())
            device.waitForIdle(800)
            if (device.findObject(By.text("New session")) != null) {
                device.swipe(w / 2, (h * 0.8).toInt(), w / 2, (h * 0.3).toInt(), 8)
                device.waitForIdle(300)
                device.pressBack()
                device.waitForIdle(400)
            }
        }
    }
}
