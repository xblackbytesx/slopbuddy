// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.share

import android.net.Uri
import com.xblackbytesx.slopbuddy.protocol.hermes.RunImage
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The photos waiting in one message box (decisions 37, 38): picked ones
 * are prepared (shrunk, metadata gone) before they count, up to
 * [RunImage.MAX_PER_MESSAGE]. Used by the agent and chat screens alike.
 */
class Attachments(
    private val scope: CoroutineScope,
    private val prep: () -> PhotoPrep,
    private val onProblem: (String) -> Unit,
) {
    private val _photos = MutableStateFlow<List<Photo>>(emptyList())
    val photos: StateFlow<List<Photo>> = _photos.asStateFlow()
    private val _preparing = MutableStateFlow(0)
    val preparing: StateFlow<Int> = _preparing.asStateFlow()

    private val room: Int get() = RunImage.MAX_PER_MESSAGE - _photos.value.size - _preparing.value

    fun add(uris: List<Uri>) {
        val take = uris.take(room.coerceAtLeast(0))
        if (uris.size > take.size) onProblem("Up to ${RunImage.MAX_PER_MESSAGE} photos per message.")
        if (take.isEmpty()) return
        _preparing.update { it + take.size }
        scope.launch {
            val p = prep()
            var failed = 0
            for (uri in take) {
                val photo = withContext(Dispatchers.IO) { p.prepare(uri) }
                if (photo != null) _photos.update { it + photo } else failed++
                _preparing.update { it - 1 }
            }
            if (failed > 0) onProblem(if (failed == 1) "That photo couldn't be read." else "$failed photos couldn't be read.")
        }
    }

    /** Ready photos from elsewhere (a share's draft). */
    fun addReady(photos: List<Photo>) {
        _photos.update { (it + photos).take(RunImage.MAX_PER_MESSAGE) }
    }

    /**
     * A copy of a photo already sent (decision 38 "Send again"), so removing
     * it here never touches the chat's own file.
     */
    fun addCopy(source: File, mime: String, width: Int, height: Int, dir: File) {
        if (room <= 0) {
            onProblem("Up to ${RunImage.MAX_PER_MESSAGE} photos per message.")
            return
        }
        _preparing.update { it + 1 }
        scope.launch {
            val copy = withContext(Dispatchers.IO) {
                runCatching {
                    dir.mkdirs()
                    val target = File(dir, UUID.randomUUID().toString() + "." + source.extension.ifEmpty { "jpg" })
                    source.copyTo(target)
                    Photo(target.path, mime, width, height)
                }.getOrNull()
            }
            if (copy != null) _photos.update { it + copy } else onProblem("That photo couldn't be read.")
            _preparing.update { it - 1 }
        }
    }

    fun remove(photo: Photo) {
        _photos.update { it - photo }
        scope.launch(Dispatchers.IO) { photo.file.delete() }
    }

    /** Empties the box for sending; [restore] puts them back if the send fails. */
    fun takeAll(): List<Photo> = _photos.value.also { _photos.value = emptyList() }

    fun restore(photos: List<Photo>) {
        if (photos.isNotEmpty()) _photos.update { photos + it }
    }
}
