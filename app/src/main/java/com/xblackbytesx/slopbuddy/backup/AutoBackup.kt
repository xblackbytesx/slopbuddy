// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.backup

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.xblackbytesx.slopbuddy.security.SecretCodec
import com.xblackbytesx.slopbuddy.security.SecretUnavailable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Where automatic backups go: a folder you picked. A file is written as
 * `<name>.partial` ([create]) and renamed once complete ([commit]), so a
 * sync tool never copies half a backup.
 */
interface BackupFolder {
    fun create(name: String): OutputStream
    fun commit(name: String)
    fun names(): List<String>
    fun delete(name: String)
}

/** A folder picked with Android's folder picker (Storage Access Framework); no storage permission. */
class SafFolder(private val resolver: ContentResolver, private val tree: Uri) : BackupFolder {
    private val parent: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private val partials = mutableMapOf<String, Uri>()

    override fun create(name: String): OutputStream {
        val partial = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", "$name.partial")
            ?: throw IOException("can't create a file in the folder")
        partials[name] = partial
        return resolver.openOutputStream(partial, "w") ?: throw IOException("can't write to the folder")
    }

    override fun commit(name: String) {
        val partial = partials.remove(name) ?: throw IOException("nothing to commit")
        DocumentsContract.renameDocument(resolver, partial, name) ?: throw IOException("can't rename in the folder")
    }

    override fun names(): List<String> = children().map { it.second }

    override fun delete(name: String) {
        children().filter { it.second == name }.forEach { (id, _) ->
            DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, id))
        }
    }

    private fun children(): List<Pair<String, String>> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        return resolver.query(uri, cols, null, null, null)?.use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }.orEmpty()
    }
}

/** A plain directory; for tests. */
class FileFolder(private val dir: File) : BackupFolder {
    override fun create(name: String): OutputStream {
        dir.mkdirs()
        return File(dir, "$name.partial").outputStream()
    }
    override fun commit(name: String) {
        if (!File(dir, "$name.partial").renameTo(File(dir, name))) throw IOException("rename failed")
    }
    override fun names(): List<String> = dir.list()?.toList().orEmpty()
    override fun delete(name: String) { File(dir, name).delete() }
}

data class AutoState(
    val on: Boolean = false,
    val folder: String? = null,
    val last: Long? = null,
    val running: Boolean = false,
    val problem: String? = null,
)

/**
 * Automatic backups to a folder you picked (decision 39), for example one
 * Syncthing or Nextcloud syncs: a continuous, encrypted copy off the phone
 * with no SlopBuddy server (decision 40).
 *
 * The passphrase is turned into the master key once, and that key is kept
 * sealed in the phone's Keystore (decision 8), bound to "auto-backup" and
 * usable only while the phone is unlocked. Each file still gets its own
 * key (see [BackupCrypto]). A new phone needs only a file and the
 * passphrase.
 *
 * A backup runs when you leave SlopBuddy and the last one is a day old or
 * more: no alarms, no wake-ups (decision 28). The newest [KEEP] stay.
 */
class AutoBackup(
    private val dir: File,
    private val secrets: SecretCodec,
    private val backups: Backups,
    private val folderFor: (Uri) -> BackupFolder,
    private val describeFolder: (Uri) -> String?,
    private val release: (Uri) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Serializable
    private data class Saved(
        val tree: String,
        val salt: String,
        val memoryKiB: Int,
        val iterations: Int,
        val parallelism: Int,
        val sealedKey: String,
        val last: Long? = null,
        val problem: String? = null,
    ) {
        override fun toString() = "Saved($tree, last=$last)" // never the sealed key
    }

    private val file = File(dir, "auto-backup.json")
    private val mutex = Mutex()
    private val _state = MutableStateFlow(AutoState())
    val state: StateFlow<AutoState> = _state.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) { publish(read()) }

    /** Turns automatic backups on for [tree] and makes the first one now. */
    suspend fun setUp(tree: Uri, passphrase: String, params: KdfParams = KdfParams()) {
        val key = withContext(Dispatchers.Default) { BackupCrypto.derive(passphrase, params) }
        val saved = Saved(
            tree = tree.toString(),
            salt = Base64.getEncoder().encodeToString(key.salt),
            memoryKiB = params.memoryKiB,
            iterations = params.iterations,
            parallelism = params.parallelism,
            sealedKey = Base64.getEncoder().encodeToString(secrets.seal(key.key, AAD)),
        )
        mutex.withLock {
            read()?.let { old -> if (old.tree != saved.tree) release(Uri.parse(old.tree)) }
            save(saved)
        }
        runNow()
    }

    suspend fun turnOff() = mutex.withLock {
        withContext(Dispatchers.IO) {
            read()?.let { release(Uri.parse(it.tree)) }
            file.delete()
            publish(null)
        }
    }

    /** When you leave the app: backs up if the last one is a day old. */
    suspend fun runIfDue() {
        val s = withContext(Dispatchers.IO) { read() } ?: return
        if (s.last == null || clock() - s.last >= DAY) runNow()
    }

    suspend fun runNow(): Boolean = mutex.withLock {
        val s = withContext(Dispatchers.IO) { read() } ?: return@withLock false
        _state.update { it.copy(running = true) }
        val problem = withContext(Dispatchers.IO) {
            try {
                val raw = secrets.open(Base64.getDecoder().decode(s.sealedKey), AAD)
                val key = BackupCrypto.MasterKey(KdfParams(s.memoryKiB, s.iterations, s.parallelism), Base64.getDecoder().decode(s.salt), raw)
                val folder = folderFor(Uri.parse(s.tree))
                val name = Backups.fileName(clock(), auto = true)
                try {
                    backups.write(folder.create(name), key, setOf(Section.CONFIG, Section.CHATS))
                    folder.commit(name)
                } catch (e: Exception) {
                    runCatching { folder.delete("$name.partial") }
                    throw e
                }
                prune(folder)
                null
            } catch (e: SecretUnavailable) {
                "This phone can't open the backup key. Set up automatic backups again."
            } catch (e: SecurityException) {
                "SlopBuddy can no longer use the folder. Pick it again."
            } catch (e: Exception) {
                "The last automatic backup failed: can't write to the folder."
            }
        }
        val next = if (problem == null) s.copy(last = clock(), problem = null) else s.copy(problem = problem)
        withContext(Dispatchers.IO) { save(next) }
        problem == null
    }

    /** Keeps the newest [KEEP] automatic backups and clears leftovers of an interrupted one. */
    private fun prune(folder: BackupFolder) {
        val names = folder.names()
        names.filter { it.startsWith(PREFIX) && it.endsWith(".partial") }.forEach(folder::delete)
        names.filter { it.startsWith(PREFIX) && it.endsWith(".slopbak") }.sortedDescending().drop(KEEP).forEach(folder::delete)
    }

    private fun read(): Saved? = runCatching { json.decodeFromString(Saved.serializer(), file.readText()) }.getOrNull()

    private fun save(s: Saved) {
        dir.mkdirs()
        val tmp = File(dir, "auto-backup.json.tmp")
        tmp.writeText(json.encodeToString(Saved.serializer(), s))
        if (!tmp.renameTo(file)) throw IOException("can't save auto backup settings")
        publish(s)
    }

    private fun publish(s: Saved?) {
        _state.value = if (s == null) AutoState() else AutoState(on = true, folder = describeFolder(Uri.parse(s.tree)), last = s.last, problem = s.problem)
    }

    companion object {
        const val KEEP = 7
        const val DAY = 86_400_000L
        private const val PREFIX = "slopbuddy-auto-"
        private const val AAD = "auto-backup"
        private val json = Json { ignoreUnknownKeys = true }

        /** What a picked folder needs to stay usable after a restart. */
        const val TREE_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
