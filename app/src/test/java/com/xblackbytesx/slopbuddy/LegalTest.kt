// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Decision 41: the app carries its license and every notice it owes. */
class LegalTest {
    // Unit tests run with the app module as the working directory.
    private val assets = File("src/main/assets")
    private val root = File("..")

    @Test fun `the license inside the app is the repository's LICENSE`() {
        assertArrayEquals(
            "assets/licenses/AGPL-3.0.txt drifted from LICENSE: copy it again",
            File(root, "LICENSE").readBytes(),
            File(assets, Legal.License.AGPL.asset!!).readBytes(),
        )
    }

    @Test fun `every license is bundled, or linked when it may be`() {
        Legal.License.entries.forEach { license ->
            val asset = license.asset
            if (asset != null) {
                val file = File(assets, asset)
                assertTrue("$asset is missing", file.isFile && file.length() > 500)
            } else {
                assertTrue("${license.name} needs its text or a link", license.url?.startsWith("https://") == true)
            }
        }
    }

    @Test fun `every component names a license`() {
        assertTrue(Legal.components.isNotEmpty())
        Legal.components.forEach { assertTrue(it.name, it.license.asset != null || it.license.url != null) }
    }

    @Test fun `every source file carries the license header`() {
        val missing = listOf("app/src", "protocol/src", "baselineprofile/src").map { File(root, it) }
            .flatMap { dir -> dir.walk().filter { it.isFile && it.extension == "kt" }.toList() }
            .filterNot { it.useLines { lines -> lines.take(3).any { l -> "SPDX-License-Identifier: AGPL-3.0-or-later" in l } } }
        assertTrue("No license header: ${missing.joinToString { it.path }}", missing.isEmpty())
    }
}
