// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.share

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Immutable
import com.xblackbytesx.slopbuddy.protocol.hermes.RunImage
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What another app shared with SlopBuddy (decision 36), read from its intent. */
data class ShareIn(val text: String, val images: List<Uri>, val dropped: Int)

object ShareIntents {
    /** null when [intent] is not a share SlopBuddy takes. */
    fun parse(intent: Intent): ShareIn? {
        val multiple = when (intent.action) {
            Intent.ACTION_SEND -> false
            Intent.ACTION_SEND_MULTIPLE -> true
            else -> return null
        }
        val text = sharedText(
            subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
            text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
        )
        val streams: List<Uri> = if (multiple) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        }
        // Only what the other app granted (content://): a file:// address could name SlopBuddy's own files.
        // Anything that is not an image fails to prepare and is counted as skipped.
        val images = streams.filter { it.scheme == ContentResolver.SCHEME_CONTENT }.take(RunImage.MAX_PER_MESSAGE)
        if (text.isBlank() && images.isEmpty()) return null
        return ShareIn(text, images, dropped = streams.size - images.size)
    }

    /**
     * A browser shares a page as its title (subject) and its address (text).
     * Both are kept, the title first, unless the text already holds it.
     */
    fun sharedText(subject: String?, text: String?): String {
        val s = subject?.trim().orEmpty()
        val t = text?.trim().orEmpty()
        return when {
            s.isEmpty() -> t
            t.isEmpty() -> s
            t.contains(s) -> t
            else -> "$s\n$t"
        }
    }
}

/** A share on its way into a session or chat: text, and photos as they are prepared. */
@Immutable
data class Draft(
    val id: String,
    val text: String,
    val photos: List<Photo> = emptyList(),
    /** Photos still being read and shrunk. */
    val preparing: Int = 0,
    /** Shared items that could not be read as images, or were over the limit. */
    val skipped: Int = 0,
)

/**
 * Shares waiting for you to pick where they go (decision 36). Nothing here
 * is ever sent by itself: a draft only fills a message box. Kept in the
 * cache with its photos, so a share survives the app being closed while you
 * choose; leftovers are pruned after two days.
 */
class DraftStore(private val dir: File, private val scope: CoroutineScope, private val prep: (File) -> PhotoPrep) {
    private val drafts = MutableStateFlow<Map<String, Draft>>(emptyMap())
    private val json = Json { ignoreUnknownKeys = true }

    /** Where every prepared photo lives, shared and picked alike. */
    val photoDir: File get() = File(dir, "photos")

    /** Starts a draft at once and prepares its photos in the background. Returns its id. */
    fun create(share: ShareIn): String {
        val id = UUID.randomUUID().toString()
        val draft = Draft(id, share.text, preparing = share.images.size, skipped = share.dropped)
        drafts.update { it + (id to draft) }
        scope.launch(Dispatchers.IO) {
            save(draft)
            if (share.images.isEmpty()) return@launch
            val photoPrep = prep(photoDir)
            for (uri in share.images) {
                val photo = photoPrep.prepare(uri)
                val d = drafts.value[id] ?: break
                val next = d.copy(
                    photos = if (photo != null) d.photos + photo else d.photos,
                    preparing = d.preparing - 1,
                    skipped = if (photo == null) d.skipped + 1 else d.skipped,
                )
                // Saved before it is shown: a draft that looks ready is ready on disk too.
                save(next)
                drafts.update { all -> if (id in all) all + (id to next) else all }
            }
        }
        return id
    }

    /** The draft as it is prepared; null once taken or unknown. */
    fun draft(id: String): Flow<Draft?> {
        current(id)
        return drafts.map { it[id] }.distinctUntilChanged()
    }

    fun current(id: String): Draft? {
        drafts.value[id]?.let { return it }
        val loaded = load(id) ?: return null
        drafts.update { if (id in it) it else it + (id to loaded) }
        return drafts.value[id]
    }

    /** Hands the draft to a message box, once; later calls get null. */
    fun take(id: String): Draft? {
        val d = current(id) ?: return null
        drafts.update { it - id }
        File(dir, "drafts/$id.json").delete()
        return d
    }

    /** Removes drafts and photos older than two days: shares never used, photos long sent. */
    fun prune(now: Long = System.currentTimeMillis()) {
        val cutoff = now - 2 * 86_400_000L
        listOf(File(dir, "drafts"), photoDir).forEach { d ->
            d.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        }
    }

    private fun save(draft: Draft) {
        val f = File(dir, "drafts/${draft.id}.json")
        f.parentFile?.mkdirs()
        f.writeText(json.encodeToString(Saved.serializer(), Saved(draft.text, draft.photos.map { SavedPhoto(it.path, it.mime, it.width, it.height) }, draft.skipped)))
    }

    private fun load(id: String): Draft? {
        val f = File(dir, "drafts/$id.json")
        if (!f.isFile) return null
        val s = runCatching { json.decodeFromString(Saved.serializer(), f.readText()) }.getOrNull() ?: return null
        val photos = s.photos.filter { File(it.path).isFile }.map { Photo(it.path, it.mime, it.width, it.height) }
        // A share interrupted mid-preparing keeps what was ready; the rest counts as skipped.
        return Draft(id, s.text, photos, preparing = 0, skipped = s.skipped)
    }

    @Serializable private data class Saved(val text: String, val photos: List<SavedPhoto>, val skipped: Int = 0)
    @Serializable private data class SavedPhoto(val path: String, val mime: String, val width: Int, val height: Int)

    companion object {
        fun forApp(cacheDir: File, scope: CoroutineScope, resolver: ContentResolver) =
            DraftStore(File(cacheDir, "share"), scope) { PhotoPrep(resolver, it) }
    }
}
