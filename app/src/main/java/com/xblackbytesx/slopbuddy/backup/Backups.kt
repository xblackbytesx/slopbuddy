// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.backup

import com.xblackbytesx.slopbuddy.data.Agent
import com.xblackbytesx.slopbuddy.data.AgentKind
import com.xblackbytesx.slopbuddy.data.AgentStore
import com.xblackbytesx.slopbuddy.data.ChatServer
import com.xblackbytesx.slopbuddy.data.Prefs
import com.xblackbytesx.slopbuddy.data.ServerKind
import com.xblackbytesx.slopbuddy.data.ServerStore
import com.xblackbytesx.slopbuddy.data.SessionModels
import com.xblackbytesx.slopbuddy.data.SignIn
import com.xblackbytesx.slopbuddy.data.chat.ChatRow
import com.xblackbytesx.slopbuddy.data.chat.ChatStore
import com.xblackbytesx.slopbuddy.data.chat.MessageRow
import com.xblackbytesx.slopbuddy.data.chat.PhotoRow
import com.xblackbytesx.slopbuddy.protocol.agent.RunModel
import com.xblackbytesx.slopbuddy.ui.theme.ThemeMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What a backup can hold; restored separately or together (decision 39). */
enum class Section { CONFIG, CHATS }

@Serializable
data class Manifest(
    val format: Int,
    val app: String,
    val made: Long,
    val config: ConfigSummary? = null,
    val chats: ChatsSummary? = null,
) {
    val sections: Set<Section> get() = buildSet { if (config != null) add(Section.CONFIG); if (chats != null) add(Section.CHATS) }
}

@Serializable data class ConfigSummary(val agents: Int, val servers: Int)
@Serializable data class ChatsSummary(val chats: Int, val messages: Int, val photos: Int)

@Serializable
data class ConfigOut(
    val agents: List<AgentOut>,
    val servers: List<ServerOut>,
    val sessionModels: Map<String, RunModel> = emptyMap(),
    val theme: String? = null,
    val trueBlack: Boolean = false,
)

@Serializable
data class AgentOut(val id: String, val name: String, val baseUrl: String, val profile: String? = null, val hue: Int, val createdAt: Long, val key: String,
    val kind: AgentKind = AgentKind.HERMES,
    /** The account of a sign-in. The sign-in itself stays on the phone: [key] is empty and a new phone signs in again (decision 43). */
    val signedInAs: String? = null,
) {
    override fun toString() = "AgentOut($id, $name)" // never the key (decision 8)
}

@Serializable
data class ServerOut(val id: String, val name: String, val kind: ServerKind, val baseUrl: String, val createdAt: Long, val key: String? = null) {
    override fun toString() = "ServerOut($id, $name)" // never the key (decision 8)
}

@Serializable
data class ChatOut(
    val id: String,
    val serverId: String,
    val model: String,
    val modelTitle: String? = null,
    val title: String,
    val titleFinal: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val usedTokens: Int? = null,
    val contextLength: Int? = null,
    val messages: List<MessageOut>,
)

@Serializable
data class MessageOut(
    val role: String,
    val content: String,
    val thinking: String? = null,
    val model: String? = null,
    val state: String = MessageRow.DONE,
    val error: String? = null,
    val createdAt: Long,
    val photos: List<PhotoOut> = emptyList(),
)

@Serializable data class PhotoOut(val name: String, val mime: String, val width: Int, val height: Int)

/** What was found in a backup before anything changes, and the key to open it with. */
class Preview(val manifest: Manifest, val key: BackupCrypto.MasterKey)

data class Restored(val agents: Int = 0, val servers: Int = 0, val chats: Int = 0, val chatsKept: Int = 0)

/**
 * Makes and restores encrypted backups (decision 39). Inside the
 * encryption is a zip: `manifest.json` first (so a preview reads only
 * that), then `config.json` and `chats.json` as JSON (not database files,
 * so an older backup restores into a newer SlopBuddy), then
 * `photos/<chat id>/<name>`.
 *
 * A restore reads and checks the whole file before it changes anything:
 * photos wait in [staging] and the JSON in memory until the last chunk has
 * authenticated, so a damaged file restores nothing at all. It never
 * deletes: same ids are replaced, everything else stays.
 */
class Backups(
    private val agents: AgentStore,
    private val servers: ServerStore,
    private val sessionModels: SessionModels,
    private val prefs: Prefs,
    private val chats: () -> ChatStore,
    private val openKey: (sealed: ByteArray, aad: String) -> String,
    private val staging: File,
    private val appVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Writes a whole backup and closes [out]. If anything fails the last
     * chunk is never sealed, so what is there can't be mistaken for one.
     */
    suspend fun write(out: OutputStream, key: BackupCrypto.MasterKey, include: Set<Section>): Manifest = withContext(Dispatchers.IO) { out.use { writeTo(it, key, include) } }

    private suspend fun writeTo(out: OutputStream, key: BackupCrypto.MasterKey, include: Set<Section>): Manifest {
        require(include.isNotEmpty())
        agents.load()
        servers.load()
        val config = if (Section.CONFIG in include) configOut() else null
        val all = if (Section.CHATS in include) chats().everything() else null
        // Only photos whose file is here go in, so the JSON and the photos always agree.
        val store = if (all != null) chats() else null
        val chatList = all?.map { (c, messages, photos) ->
            ChatOut(
                c.id, c.serverId, c.model, c.modelTitle, c.title, c.titleFinal, c.createdAt, c.updatedAt, c.usedTokens, c.contextLength,
                messages.map { m ->
                    MessageOut(
                        m.role, m.content, m.thinking, m.model, m.state, m.error, m.createdAt,
                        photos[m.id].orEmpty().filter { store!!.fileOf(it).isFile }.map { PhotoOut(File(it.file).name, it.mime, it.width, it.height) },
                    )
                },
            )
        }
        val manifest = Manifest(
            format = BackupCrypto.VERSION,
            app = appVersion,
            made = clock(),
            config = config?.let { ConfigSummary(it.agents.size, it.servers.size) },
            chats = chatList?.let { list -> ChatsSummary(list.size, list.sumOf { it.messages.size }, list.sumOf { c -> c.messages.sumOf { it.photos.size } }) },
        )
        val sealed = BackupCrypto.encrypt(out, key)
        ZipOutputStream(sealed).let { zip ->
            zip.entry("manifest.json", json.encodeToString(Manifest.serializer(), manifest).encodeToByteArray())
            config?.let { zip.entry("config.json", json.encodeToString(ConfigOut.serializer(), it).encodeToByteArray()) }
            chatList?.let { zip.entry("chats.json", json.encodeToString(chatsSerializer, it).encodeToByteArray()) }
            all?.forEach { (c, _, photos) ->
                photos.values.flatten().forEach { p ->
                    val f = store!!.fileOf(p)
                    if (f.isFile) {
                        zip.putNextEntry(ZipEntry("photos/${c.id}/${f.name}"))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            zip.finish()
        }
        sealed.close()
        return manifest
    }

    private suspend fun configOut(): ConfigOut = ConfigOut(
        agents = agents.agents.value.orEmpty().map { a ->
            val key = if (a.signIn != null) "" else openKey(Base64.getDecoder().decode(a.sealedKey), a.id)
            AgentOut(a.id, a.name, a.baseUrl, a.profile, a.hue, a.createdAt, key, a.kind, a.signIn?.username)
        },
        servers = servers.servers.value.orEmpty().map { s ->
            ServerOut(s.id, s.name, s.kind, s.baseUrl, s.createdAt, s.sealedKey?.let { openKey(Base64.getDecoder().decode(it), s.id) })
        },
        sessionModels = sessionModels.all(),
        theme = prefs.theme.value.name,
        trueBlack = prefs.trueBlack.value,
    )

    /** Opens the backup with [passphrase] and reads what it holds. Changes nothing. */
    suspend fun preview(input: InputStream, passphrase: String): Preview = withContext(Dispatchers.IO) {
        input.use {
            val header = BackupCrypto.readHeader(it)
            val key = BackupCrypto.derive(passphrase, header.params, header.argonSalt)
            try {
                val zip = ZipInputStream(BackupCrypto.decrypt(it, header, key))
                val first = zip.nextEntry ?: throw BackupError.Damaged()
                if (first.name != "manifest.json") throw BackupError.Damaged()
                Preview(json.decodeFromString(Manifest.serializer(), zip.readLimited(64 * 1024).decodeToString()), key)
            } catch (e: ZipException) {
                throw BackupError.Damaged()
            } catch (e: SerializationException) {
                throw BackupError.Damaged()
            }
        }
    }

    /** Restores [sections] from a backup opened with [preview]'s key. */
    suspend fun restore(input: InputStream, key: BackupCrypto.MasterKey, sections: Set<Section>): Restored = withContext(Dispatchers.IO) {
        val stage = File(staging, "restore-" + UUID.randomUUID()).apply { mkdirs() }
        try {
            var config: ConfigOut? = null
            var chatList: List<ChatOut>? = null
            input.use { raw ->
                val header = BackupCrypto.readHeader(raw)
                if (!header.argonSalt.contentEquals(key.salt) || header.params != key.params) throw BackupError.WrongPassphrase()
                val plain = BackupCrypto.decrypt(raw, header, key)
                val zip = ZipInputStream(plain)
                var entries = 0
                // The preview already opened this file with this key: a chunk that fails now is damage, not the passphrase.
                try {
                    while (true) {
                        val e = zip.nextEntry ?: break
                        if (++entries > MAX_ENTRIES) throw BackupError.Damaged()
                        when {
                            e.name == "manifest.json" -> zip.readLimited(64 * 1024)
                            e.name == "config.json" -> config = json.decodeFromString(ConfigOut.serializer(), zip.readLimited(4 * 1024 * 1024).decodeToString())
                            e.name == "chats.json" -> chatList = json.decodeFromString(chatsSerializer, zip.readLimited(512 * 1024 * 1024).decodeToString())
                            PHOTO.matches(e.name) -> {
                                val (chatId, name) = e.name.removePrefix("photos/").split('/')
                                if (Section.CHATS in sections) {
                                    val target = File(stage, "$chatId/$name").apply { parentFile!!.mkdirs() }
                                    target.outputStream().use { out -> zip.copyLimited(out, 32L * 1024 * 1024) }
                                } else {
                                    zip.copyLimited(OutputStream.nullOutputStream(), 32L * 1024 * 1024)
                                }
                            }
                            else -> throw BackupError.Damaged()
                        }
                    }
                    // Read to the very end, so the last chunk is checked before anything is applied.
                    val rest = ByteArray(8192)
                    while (plain.read(rest) != -1) { /* checked by reading */ }
                } catch (e: BackupError.WrongPassphrase) {
                    throw BackupError.Damaged()
                } catch (e: ZipException) {
                    throw BackupError.Damaged()
                } catch (e: SerializationException) {
                    throw BackupError.Damaged()
                }
            }
            config?.let(::check)
            chatList?.let(::check)
            try {
                var result = Restored()
                if (Section.CONFIG in sections) config?.let { c -> result = applyConfig(c) }
                if (Section.CHATS in sections) chatList?.let { list -> result = applyChats(list, stage, result) }
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw RestoreInterrupted(e)
            }
        } finally {
            stage.deleteRecursively()
        }
    }

    /**
     * Ids become folder and map names, and `..` as a chat id would once have
     * reached outside the photo folder. The passphrase proves who could write
     * the file, not that they meant well: a backup can be handed to you.
     */
    private fun check(list: List<ChatOut>) {
        val sound = list.all { c -> ID.matches(c.id) && c.messages.all { m -> m.photos.all { PHOTO_NAME.matches(it.name) } } }
        if (!sound || list.distinctBy { it.id }.size != list.size) throw BackupError.Damaged()
    }

    private fun check(c: ConfigOut) {
        val ids = c.agents.map { it.id } + c.servers.map { it.id }
        val addresses = c.agents.map { it.baseUrl } + c.servers.map { it.baseUrl }
        val sound = ids.all(ID::matches) && ids.distinct().size == ids.size && addresses.all { it.toHttpUrlOrNull() != null } &&
            c.agents.all { it.hue in 0 until AgentStore.HUES }
        if (!sound) throw BackupError.Damaged()
    }

    private suspend fun applyConfig(c: ConfigOut): Restored {
        agents.load()
        servers.load()
        agents.restore(c.agents.map { a ->
            Agent(a.id, a.name, a.baseUrl, a.profile, "", a.hue, a.createdAt, a.kind, a.signedInAs?.let { SignIn(it, until = 0) }) to a.key
        })
        servers.restore(c.servers.map { s -> ChatServer(s.id, s.name, s.kind, s.baseUrl, sealedKey = null, createdAt = s.createdAt) to s.key })
        sessionModels.putAll(c.sessionModels)
        c.theme?.let { name -> runCatching { ThemeMode.valueOf(name) }.getOrNull()?.let(prefs::setTheme) }
        prefs.setTrueBlack(c.trueBlack)
        return Restored(agents = c.agents.size, servers = c.servers.size)
    }

    /** The newer copy of each chat wins; one that is newer on this phone stays as it is. */
    private suspend fun applyChats(list: List<ChatOut>, stage: File, so: Restored): Restored {
        val store = chats()
        var restored = 0
        var kept = 0
        for (c in list) {
            val here = store.chatNow(c.id)
            if (here != null && here.updatedAt >= c.updatedAt) {
                kept++
                continue
            }
            val row = ChatRow(c.id, c.serverId, c.model, c.modelTitle, c.title, c.titleFinal, c.createdAt, c.updatedAt, c.usedTokens, c.contextLength)
            val messages = c.messages.map { m ->
                MessageRow(chatId = c.id, role = m.role, content = m.content, thinking = m.thinking, model = m.model, state = m.state, error = m.error, createdAt = m.createdAt) to
                    m.photos.filter { File(stage, "${c.id}/${it.name}").isFile }
                        .map { p -> PhotoRow(messageId = 0, position = 0, file = "${c.id}/${p.name}", mime = p.mime, width = p.width, height = p.height) }
            }
            store.restore(row, messages, File(stage, c.id).takeIf { it.isDirectory })
            restored++
        }
        return so.copy(chats = restored, chatsKept = kept)
    }

    companion object {
        private const val MAX_ENTRIES = 200_000
        /** No path tricks: a chat id and a plain file name, nothing else. */
        private const val ID_CHARS = "[A-Za-z0-9-]{1,64}"
        private const val PHOTO_CHARS = "[A-Za-z0-9_-]{1,128}\\.(jpg|jpeg|png|gif|webp)"
        private val ID = Regex(ID_CHARS)
        private val PHOTO_NAME = Regex(PHOTO_CHARS)
        private val PHOTO = Regex("photos/$ID_CHARS/$PHOTO_CHARS")
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val chatsSerializer = ListSerializer(ChatOut.serializer())

        /** `slopbuddy-2026-12-13.slopbak`, the name offered when saving. */
        fun fileName(now: Long, auto: Boolean = false): String {
            val t = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
            val day = "%04d-%02d-%02d".format(t.year, t.monthValue, t.dayOfMonth)
            return if (auto) "slopbuddy-auto-$day-%02d%02d%02d.slopbak".format(t.hour, t.minute, t.second) else "slopbuddy-$day.slopbak"
        }

        private fun ZipOutputStream.entry(name: String, bytes: ByteArray) {
            putNextEntry(ZipEntry(name))
            write(bytes)
            closeEntry()
        }

        private fun InputStream.readLimited(max: Int): ByteArray {
            val out = ByteArrayOutputStream()
            copyLimited(out, max.toLong())
            return out.toByteArray()
        }

        private fun InputStream.copyLimited(out: OutputStream, max: Long) {
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = read(buf)
                if (n == -1) break
                total += n
                if (total > max) throw BackupError.Damaged()
                out.write(buf, 0, n)
            }
        }
    }
}
