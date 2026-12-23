// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.data

import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/**
 * One small JSON file, replaced atomically: an app that ends halfway
 * through a write keeps the old content. Callers serialize their own
 * read-then-write (each store has a mutex).
 */
internal class JsonFile<T>(private val path: File, private val serializer: KSerializer<T>) {
    private val file = AtomicFile(path)

    /** null when there is no file yet, or nothing readable in it. */
    suspend fun read(): T? = withContext(Dispatchers.IO) {
        runCatching { json.decodeFromString(serializer, file.readFully().decodeToString()) }.getOrNull()
    }

    suspend fun write(value: T) = withContext(Dispatchers.IO) {
        path.parentFile?.mkdirs()
        val out = file.startWrite()
        try {
            out.write(json.encodeToString(serializer, value).encodeToByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    suspend fun delete() = withContext(Dispatchers.IO) { file.delete() }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}
