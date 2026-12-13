// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy

/**
 * What SlopBuddy tells everyone who gets it (decision 41): its own
 * copyright, license, warranty disclaimer and where the source is, and
 * the notices of everything it ships with. A new dependency in the APK
 * gets an entry in [components] in the same change.
 */
object Legal {
    const val SOURCE_URL = "https://github.com/xblackbytesx/slopbuddy"
    const val COPYRIGHT = "Copyright (C) 2026 xblackbytesx"

    const val NOTICE =
        "SlopBuddy is free software: you can redistribute it and/or modify it under the terms of the " +
            "GNU Affero General Public License as published by the Free Software Foundation, either " +
            "version 3 of the License, or (at your option) any later version.\n\n" +
            "SlopBuddy is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; " +
            "without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. " +
            "See the GNU Affero General Public License for more details."

    /** A license: its full text bundled in assets/licenses, or (for CC BY) a link to it. */
    enum class License(val title: String, val asset: String?, val url: String? = null) {
        AGPL("GNU Affero General Public License 3.0", "licenses/AGPL-3.0.txt"),
        APACHE("Apache License 2.0", "licenses/Apache-2.0.txt"),
        MIT_BOUNCY_CASTLE("MIT License", "licenses/bouncycastle-MIT.txt"),
        BSD2("BSD 2-Clause License", "licenses/commonmark-BSD-2-Clause.txt"),
        OFL_FIGTREE("SIL Open Font License 1.1", "licenses/figtree-OFL.txt"),
        OFL_FRAUNCES("SIL Open Font License 1.1", "licenses/fraunces-OFL.txt"),
        CC_BY_3_US("Creative Commons Attribution 3.0 United States", null, "https://creativecommons.org/licenses/by/3.0/us/"),
    }

    data class Component(val name: String, val by: String, val license: License, val notice: String? = null)

    val components = listOf(
        Component("Android Jetpack (AndroidX): Compose, Material 3, Navigation 3, Room, Lifecycle, Activity, Core", "The Android Open Source Project", License.APACHE),
        Component("Guava", "Google", License.APACHE),
        Component("Kotlin standard library", "JetBrains s.r.o. and contributors", License.APACHE),
        Component(
            "kotlinx.coroutines", "JetBrains s.r.o. and contributors", License.APACHE,
            notice = "kotlinx.coroutines library.\nCopyright 2016-2024 JetBrains s.r.o and contributors",
        ),
        Component("kotlinx.serialization", "JetBrains s.r.o. and contributors", License.APACHE),
        Component("Compose Multiplatform libraries", "JetBrains s.r.o. and contributors", License.APACHE),
        Component("OkHttp and Okio", "Square, Inc.", License.APACHE),
        Component("JSpecify annotations", "The JSpecify Authors", License.APACHE),
        Component("Bouncy Castle (backups)", "Copyright (c) 2000-2026 The Legion of the Bouncy Castle Inc.", License.MIT_BOUNCY_CASTLE),
        Component("commonmark-java", "Copyright (c) 2015, Atlassian Pty Ltd", License.BSD2),
        Component("Figtree font", "Copyright 2022 The Figtree Project Authors", License.OFL_FIGTREE),
        Component("Fraunces font", "Copyright 2018 The Fraunces Project Authors", License.OFL_FRAUNCES),
        Component(
            "EFF large wordlist (suggested passphrases)", "Electronic Frontier Foundation", License.CC_BY_3_US,
            notice = "From https://www.eff.org/dice. Changed: the dice numbers are removed, one word per line.",
        ),
    )
}
