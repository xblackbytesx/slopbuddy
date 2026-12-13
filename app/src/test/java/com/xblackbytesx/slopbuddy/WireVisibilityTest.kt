// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy

import com.xblackbytesx.slopbuddy.data.Agent
import com.xblackbytesx.slopbuddy.protocol.hermes.HermesSession
import java.io.File
import java.lang.reflect.Modifier
import java.util.jar.JarFile
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * kotlinx-serialization resolves `serializer()` through the class's
 * Companion at every call site. A private companion on a @Serializable class
 * passes every JVM test (HotSpot skips the access check) but throws
 * IllegalAccessError on a phone (ART does not). So: every class that has a
 * generated `$serializer` in the app and protocol code must expose a public
 * Companion. Classes are found by scanning, so new ones are covered.
 */
class WireVisibilityTest {

    @Test fun `every serializable class has a public companion`() {
        val serializable = listOf(Agent::class.java, HermesSession::class.java)
            .flatMap { classNamesNextTo(it) }
            .filter { it.endsWith("\$\$serializer") }
            .map { it.removeSuffix("\$\$serializer") }
            .distinct()
        assertTrue("found no serializable classes; the scan is broken", serializable.size >= 5)
        val loader = javaClass.classLoader
        val bad = serializable.filter { name ->
            val type = Class.forName(name, false, loader)
            val field = runCatching { type.getDeclaredField("Companion") }.getOrNull()
            // Enums and objects without a Companion field use other paths; only a hidden one is a bug.
            field != null && !(Modifier.isPublic(field.modifiers) && Modifier.isPublic(field.type.modifiers))
        }
        assertTrue("private Companion on @Serializable: $bad", bad.isEmpty())
    }

    /** Every class name in the directory or jar that [anchor] was loaded from. */
    private fun classNamesNextTo(anchor: Class<*>): List<String> {
        val root = File(requireNotNull(anchor.protectionDomain).codeSource.location.toURI())
        val names = if (root.isDirectory) {
            root.walkTopDown().filter { it.extension == "class" }.map { it.relativeTo(root).path }.toList()
        } else {
            JarFile(root).use { jar -> jar.entries().toList().map { it.name }.filter { it.endsWith(".class") } }
        }
        return names.map { it.removeSuffix(".class").replace(File.separatorChar, '.').replace('/', '.') }
            .filter { it.startsWith("com.xblackbytesx.slopbuddy") }
    }
}
