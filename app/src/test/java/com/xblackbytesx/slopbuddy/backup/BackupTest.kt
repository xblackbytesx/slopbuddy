// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.backup

import android.net.Uri
import androidx.room.Room
import com.xblackbytesx.slopbuddy.data.AgentKind
import com.xblackbytesx.slopbuddy.data.AgentStore
import com.xblackbytesx.slopbuddy.data.SignIn
import com.xblackbytesx.slopbuddy.data.Prefs
import com.xblackbytesx.slopbuddy.data.ServerKind
import com.xblackbytesx.slopbuddy.data.ServerStore
import com.xblackbytesx.slopbuddy.data.SessionModels
import com.xblackbytesx.slopbuddy.data.chat.ChatDb
import com.xblackbytesx.slopbuddy.data.chat.ChatStore
import com.xblackbytesx.slopbuddy.data.chat.MessageRow
import com.xblackbytesx.slopbuddy.protocol.agent.RunModel
import com.xblackbytesx.slopbuddy.security.SecretCodec
import com.xblackbytesx.slopbuddy.security.SecretUnavailable
import com.xblackbytesx.slopbuddy.share.Photo
import com.xblackbytesx.slopbuddy.ui.theme.ThemeMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Bound to its owner like the real SecretBox: opening with another id fails. */
private class PhoneCodec(private val phone: String) : SecretCodec {
    var locked = false
    override fun seal(plain: ByteArray, aad: String) = "$phone|$aad|".toByteArray() + plain
    override fun open(sealed: ByteArray, aad: String): ByteArray {
        if (locked) throw SecretUnavailable("locked", temporary = true)
        val prefix = "$phone|$aad|".toByteArray()
        if (!sealed.copyOfRange(0, minOf(prefix.size, sealed.size)).contentEquals(prefix)) throw SecretUnavailable("wrong owner")
        return sealed.copyOfRange(prefix.size, sealed.size)
    }
}

/** One phone's worth of stores, in its own folder. */
private class Phone(root: File, name: String) {
    val dir = File(root, name).apply { mkdirs() }
    val codec = PhoneCodec(name)
    val agents = AgentStore(dir) { p, aad -> codec.seal(p.encodeToByteArray(), aad) }
    val servers = ServerStore(dir) { p, aad -> codec.seal(p.encodeToByteArray(), aad) }
    val models = SessionModels(dir)
    val prefs = Prefs(RuntimeEnvironment.getApplication())
    val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDb::class.java).allowMainThreadQueries().build()
    val chats = ChatStore(db, File(dir, "chat-photos"))
    val backups = Backups(
        agents, servers, models, prefs, { chats },
        openKey = { sealed, aad -> codec.open(sealed, aad).decodeToString() },
        staging = File(dir, "cache"), appVersion = "0.2.0", clock = { 1_765_000_000_000 },
    )
    fun key(sealed: String, id: String) = codec.open(Base64.getDecoder().decode(sealed), id).decodeToString()
}

/** A plain directory in place of the folder you pick. */
private class FileFolder(private val dir: File) : BackupFolder {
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

/** Decision 39: the file format and what a restore does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = android.app.Application::class)
class BackupTest {
    @get:Rule val tmp = TemporaryFolder()
    /** Cheap Argon2 for tests; the app uses the default 64 MiB, 3 passes. */
    private val fast = KdfParams(memoryKiB = 8_192, iterations = 1, parallelism = 1)
    private lateinit var old: Phone
    private lateinit var new: Phone

    @Before fun phones() {
        old = Phone(tmp.root, "old")
        new = Phone(tmp.root, "new")
    }

    @After fun close() {
        old.db.close()
        new.db.close()
    }

    private fun sealed(plain: ByteArray, pass: String = "correct horse battery staple"): ByteArray {
        val out = ByteArrayOutputStream()
        BackupCrypto.encrypt(out, BackupCrypto.derive(pass, fast)).use { it.write(plain) }
        return out.toByteArray()
    }

    private fun opened(file: ByteArray, pass: String = "correct horse battery staple"): ByteArray {
        val input = ByteArrayInputStream(file)
        val header = BackupCrypto.readHeader(input)
        return BackupCrypto.decrypt(input, header, BackupCrypto.derive(pass, header.params, header.argonSalt)).readBytes()
    }

    @Test fun `content survives the round trip at every chunk edge`() {
        val random = SecureRandom()
        for (size in listOf(0, 1, BackupCrypto.CHUNK - 1, BackupCrypto.CHUNK, BackupCrypto.CHUNK + 1, 3 * BackupCrypto.CHUNK, 200_001)) {
            val plain = ByteArray(size).also(random::nextBytes)
            assertArrayEquals("size $size", plain, opened(sealed(plain)))
        }
    }

    @Test fun `a wrong passphrase, a changed byte, a cut or an addition never opens`() {
        val file = sealed(ByteArray(3 * BackupCrypto.CHUNK + 500) { it.toByte() })
        assertThrows(BackupError.WrongPassphrase::class.java) { opened(file, "Correct horse battery staple") }
        assertThrows(BackupError.NotABackup::class.java) { opened("PK\u0003\u0004 a zip, not a backup".toByteArray()) }

        val header = BackupCrypto.Header(fast, ByteArray(16), ByteArray(16)).bytes.size
        val chunk = BackupCrypto.CHUNK + 16
        fun changed(at: Int) = file.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
        // In the second chunk, and in the file salt (part of every chunk's associated data).
        assertThrows(BackupError.Damaged::class.java) { opened(changed(header + chunk + 100)) }
        assertThrows(BackupError.WrongPassphrase::class.java) { opened(changed(header - 3)) }
        // Cut at a chunk edge: the new last chunk was not sealed as last.
        assertThrows(BackupError.Damaged::class.java) { opened(file.copyOf(header + 2 * chunk)) }
        assertThrows(BackupError.Damaged::class.java) { opened(file.copyOf(file.size - 7)) }
        assertThrows(BackupError.Damaged::class.java) { opened(file + ByteArray(40)) }
        // Two chunks swapped.
        val swapped = file.copyOf().also {
            System.arraycopy(file, header + chunk, it, header, chunk)
            System.arraycopy(file, header, it, header + chunk, chunk)
        }
        assertThrows(BackupError.WrongPassphrase::class.java) { opened(swapped) }
    }

    @Test fun `a crafted header can't demand huge memory, and two files never share a key`() {
        val file = sealed(byteArrayOf(1, 2, 3))
        val greedy = file.copyOf().also { it[10] = 0x7F } // memory KiB, high byte
        assertThrows(BackupError.NotABackup::class.java) { BackupCrypto.readHeader(ByteArrayInputStream(greedy)) }
        for ((memory, fine) in listOf(128 * 1024 to true, 128 * 1024 + 1 to false)) {
            val header = BackupCrypto.Header(KdfParams(memory, 3, 1), ByteArray(16), ByteArray(16)).bytes
            assertEquals("$memory KiB", fine, runCatching { BackupCrypto.readHeader(ByteArrayInputStream(header)) }.isSuccess)
        }
        val key = BackupCrypto.derive("pass phrase here", fast)
        val a = ByteArrayOutputStream().also { o -> BackupCrypto.encrypt(o, key).use { it.write(ByteArray(64)) } }.toByteArray()
        val b = ByteArrayOutputStream().also { o -> BackupCrypto.encrypt(o, key).use { it.write(ByteArray(64)) } }.toByteArray()
        assertNotEquals("same key, same content, still different files", a.toList(), b.toList())
    }

    private fun seed() = runBlocking {
        old.agents.load()
        old.servers.load()
        val agent = old.agents.add("Sir SlopALot", "https://hermes.example.org", null, "agent-secret")
        val server = old.servers.add("Converge", ServerKind.CONVERGE, "https://converge.example.org/v1", "server-secret")
        old.models.set(agent.id, "s1", RunModel("claude-sonnet-5.5", "openrouter"))
        old.prefs.setTheme(ThemeMode.DARK)
        old.prefs.setTrueBlack(true)
        val photo = File(old.dir, "cache/leaf.jpg").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9, 9)) }
        val chat = old.chats.create(server.id, "trip-planner", "Trip planner", 131072, "Is this leaf too yellow?", listOf(Photo(photo.path, "image/jpeg", 4, 3)))
        old.chats.saveAnswer(chat, "A little.", "thinking", "trip-planner", MessageRow.DONE, null, 3000, 131072)
        Triple(agent.id, server.id, chat)
    }

    private fun backup(include: Set<Section>, pass: String = "six random words in a row"): ByteArray = runBlocking {
        ByteArrayOutputStream().also { old.backups.write(it, BackupCrypto.derive(pass, fast), include) }.toByteArray()
    }

    @Test fun `connections alone come back with keys sealed for the new phone`(): Unit = runBlocking {
        val (agentId, serverId, _) = seed()
        val file = backup(setOf(Section.CONFIG, Section.CHATS))
        val preview = new.backups.preview(ByteArrayInputStream(file), "six random words in a row")
        assertEquals(ConfigSummary(1, 1), preview.manifest.config)
        assertEquals(ChatsSummary(1, 2, 1), preview.manifest.chats)

        val done = new.backups.restore(ByteArrayInputStream(file), preview.key, setOf(Section.CONFIG))
        assertEquals(Restored(agents = 1, servers = 1), done)
        val agent = new.agents.agents.value!!.single()
        assertEquals(agentId, agent.id)
        assertEquals("agent-secret", new.key(agent.sealedKey, agentId))
        assertThrows("the old phone's sealing doesn't carry over", SecretUnavailable::class.java) { old.key(agent.sealedKey, agentId) }
        assertEquals("server-secret", new.key(new.servers.find(serverId)!!.sealedKey!!, serverId))
        assertEquals(RunModel("claude-sonnet-5.5", "openrouter"), new.models.get(agentId, "s1"))
        assertEquals(ThemeMode.DARK, new.prefs.theme.value)
        assertTrue("no chats were asked for", new.chats.everything().isEmpty())
    }

    @Test fun `tokens travel in a backup, sign-ins never do`(): Unit = runBlocking {
        old.agents.load()
        val token = old.agents.add("Limited", "https://ody.example.org", null, "ody_secret", AgentKind.ODYSSEUS)
        val signed = old.agents.add("Full", "https://ody.example.org", null, "session-secret", AgentKind.ODYSSEUS, SignIn("anna", 99))
        old.servers.load()
        val file = backup(setOf(Section.CONFIG))
        val key = new.backups.preview(ByteArrayInputStream(file), "six random words in a row").key
        new.backups.restore(ByteArrayInputStream(file), key, setOf(Section.CONFIG))
        val back = new.agents.find(token.id)!!
        assertEquals(AgentKind.ODYSSEUS to null, back.kind to back.signIn)
        assertEquals("ody_secret", new.key(back.sealedKey, back.id))
        // The new phone knows the account, and that it has to sign in.
        val full = new.agents.find(signed.id)!!
        assertEquals("" to SignIn("anna", 0), full.sealedKey to full.signIn)

        // Restoring over an agent that is signed in leaves that sign-in alone.
        new.agents.reconnect(signed.id, "fresh-session", SignIn("anna", 123))
        new.backups.restore(ByteArrayInputStream(file), key, setOf(Section.CONFIG))
        val kept = new.agents.find(signed.id)!!
        assertEquals("fresh-session" to SignIn("anna", 123), new.key(kept.sealedKey, kept.id) to kept.signIn)
    }

    @Test fun `chats alone come back with their photos, and the newer copy wins`(): Unit = runBlocking {
        val (_, _, chatId) = seed()
        val file = backup(setOf(Section.CONFIG, Section.CHATS))
        val key = new.backups.preview(ByteArrayInputStream(file), "six random words in a row").key
        assertEquals(Restored(chats = 1), new.backups.restore(ByteArrayInputStream(file), key, setOf(Section.CHATS)))
        assertNull("no connections were asked for", new.agents.agents.value?.firstOrNull())
        val (chat, messages, photos) = new.chats.everything().single()
        assertEquals(chatId, chat.id)
        assertEquals(listOf("Is this leaf too yellow?", "A little."), messages.map { it.content })
        assertEquals("thinking", messages[1].thinking)
        val photo = photos.values.flatten().single()
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9, 9), new.chats.fileOf(photo).readBytes())

        // Kept going on the new phone: an older backup leaves it alone.
        new.chats.addYours(chatId, "Newer words on the new phone")
        val again = new.backups.restore(ByteArrayInputStream(file), key, setOf(Section.CHATS))
        assertEquals(Restored(chats = 0, chatsKept = 1), again)
        assertEquals(3, new.chats.everything().single().second.size)
        assertTrue("staging is cleaned up", File(new.dir, "cache").list().isNullOrEmpty())
    }

    @Test fun `a damaged backup restores nothing at all`(): Unit = runBlocking {
        seed()
        val file = backup(setOf(Section.CONFIG, Section.CHATS))
        val key = new.backups.preview(ByteArrayInputStream(file), "six random words in a row").key
        val cut = file.copyOf(file.size - 5)
        assertThrows(BackupError.Damaged::class.java) { runBlocking { new.backups.restore(ByteArrayInputStream(cut), key, setOf(Section.CONFIG, Section.CHATS)) } }
        new.agents.load()
        assertTrue(new.agents.agents.value!!.isEmpty())
        assertTrue(new.chats.everything().isEmpty())
        assertThrows(BackupError.WrongPassphrase::class.java) { runBlocking { new.backups.preview(ByteArrayInputStream(file), "six random words in a raw") } }
    }

    /** A backup can be handed to you: whoever wrote it knows the passphrase, and may mean harm. */
    @Test fun `a chat id or photo name can't reach outside the photo folder`(): Unit = runBlocking {
        fun crafted(id: String, photo: String): ByteArray {
            val chat = ChatOut(
                id, "s", "m", null, "t", true, 1, 1, null, null,
                listOf(MessageOut("user", "hi", createdAt = 1, photos = listOf(PhotoOut(photo, "image/jpeg", 1, 1)))),
            )
            val zip = ByteArrayOutputStream()
            ZipOutputStream(zip).use { z ->
                z.putNextEntry(ZipEntry("manifest.json"))
                z.write(Json.encodeToString(Manifest.serializer(), Manifest(BackupCrypto.VERSION, "0", 0, null, ChatsSummary(1, 1, 1))).encodeToByteArray())
                z.putNextEntry(ZipEntry("chats.json"))
                z.write(Json.encodeToString(ListSerializer(ChatOut.serializer()), listOf(chat)).encodeToByteArray())
            }
            return sealed(zip.toByteArray())
        }
        suspend fun restore(file: ByteArray): Restored {
            val key = new.backups.preview(ByteArrayInputStream(file), "correct horse battery staple").key
            return new.backups.restore(ByteArrayInputStream(file), key, setOf(Section.CHATS))
        }
        for ((id, photo) in listOf(".." to "a.jpg", "a/b" to "a.jpg", "c1" to "../a.jpg", "" to "a.jpg")) {
            assertThrows("$id $photo", BackupError.Damaged::class.java) { runBlocking { restore(crafted(id, photo)) } }
        }
        assertTrue(new.chats.everything().isEmpty())
        assertEquals("an ordinary one restores", 1, restore(crafted("c1", "a.jpg")).chats)
    }

    @Test fun `a backup that couldn't be finished never opens`(): Unit = runBlocking {
        val (_, _, chat) = seed()
        val random = SecureRandom()
        // Words that don't compress, so the file spans many chunks.
        old.chats.addYours(chat, Base64.getEncoder().encodeToString(ByteArray(400_000).also(random::nextBytes)))
        val kept = ByteArrayOutputStream()
        var closed = false
        val full = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (kept.size() > 150_000) throw IOException("no space left")
                kept.write(b, off, len)
            }
            override fun close() { closed = true }
        }
        assertThrows(IOException::class.java) { runBlocking { old.backups.write(full, BackupCrypto.derive("six random words in a row", fast), setOf(Section.CHATS)) } }
        assertTrue("closed", closed)
        assertTrue(kept.size() > 100_000)
        assertThrows(BackupError.Damaged::class.java) { opened(kept.toByteArray(), "six random words in a row") }
    }

    @Test fun `an automatic backup skips a locked phone without complaint`(): Unit = runBlocking {
        seed()
        var now = 1_765_000_000_000L
        val folder = File(tmp.root, "Locked")
        val auto = AutoBackup(old.dir, old.codec, old.backups, { FileFolder(folder) }, { "Locked" }, {}, clock = { now })
        auto.setUp(Uri.parse("content://tree/Locked"), "six random words in a row", fast)
        now += AutoBackup.DAY
        old.codec.locked = true
        auto.runIfDue()
        assertEquals(1, folder.list()!!.size)
        assertNull(auto.state.value.problem)
        old.codec.locked = false
        auto.runIfDue()
        assertEquals("the next time makes up for it", 2, folder.list()!!.size)
    }

    @Test fun `a backup of only chats holds no keys`(): Unit = runBlocking {
        seed()
        val file = backup(setOf(Section.CHATS))
        val input = ByteArrayInputStream(file)
        val header = BackupCrypto.readHeader(input)
        val plain = BackupCrypto.decrypt(input, header, BackupCrypto.derive("six random words in a row", header.params, header.argonSalt)).readBytes()
        val text = String(plain, Charsets.ISO_8859_1)
        assertFalse("agent-secret" in text || "server-secret" in text)
        assertFalse("config.json" in text)
        assertNull(new.backups.preview(ByteArrayInputStream(file), "six random words in a row").manifest.config)
    }

    @Test fun `automatic backups run daily, keep seven, and never leave half a file`(): Unit = runBlocking {
        seed()
        var now = 1_765_000_000_000L
        val folder = File(tmp.root, "Sync")
        val auto = AutoBackup(old.dir, old.codec, old.backups, { FileFolder(folder) }, { "Sync" }, {}, clock = { now })
        auto.setUp(Uri.parse("content://tree/Sync"), "six random words in a row", fast)
        assertEquals(1, folder.list()!!.size)
        assertTrue(auto.state.value.on && auto.state.value.problem == null)

        now += 3_600_000
        auto.runIfDue()
        assertEquals("not due within a day", 1, folder.list()!!.size)
        File(folder, "slopbuddy-auto-stale.slopbak.partial").writeBytes(byteArrayOf(1))
        repeat(9) {
            now += AutoBackup.DAY
            auto.runIfDue()
        }
        val names = folder.list()!!.sorted()
        assertEquals(AutoBackup.KEEP, names.size)
        assertTrue(names.all { it.startsWith("slopbuddy-auto-") && it.endsWith(".slopbak") })

        // Any of them opens with the passphrase alone, on a new phone.
        val newest = File(folder, names.last()).readBytes()
        val preview = new.backups.preview(ByteArrayInputStream(newest), "six random words in a row")
        assertEquals(Restored(agents = 1, servers = 1, chats = 1), new.backups.restore(ByteArrayInputStream(newest), preview.key, setOf(Section.CONFIG, Section.CHATS)))

        auto.turnOff()
        assertFalse(auto.state.value.on)
        assertFalse(File(old.dir, "auto-backup.json").exists())
    }

    @Test fun `suggested passphrases are six words from the full list`() {
        val words = RuntimeEnvironment.getApplication().resources.openRawResource(com.xblackbytesx.slopbuddy.R.raw.eff_large_wordlist)
            .bufferedReader().readLines().filter { it.isNotBlank() }
        assertEquals(7776, words.size)
        val p = Passphrase.suggest(words)
        assertEquals(6, p.split(' ').size)
        assertTrue(p.split(' ').all { it in words })
        assertFalse(Passphrase.acceptable("short one"))
        assertTrue(Passphrase.acceptable("a much longer one"))
        assertThrows(IllegalArgumentException::class.java) { Passphrase.suggest(words.take(100)) }
    }
}
