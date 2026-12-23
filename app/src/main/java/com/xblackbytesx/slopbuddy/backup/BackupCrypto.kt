// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.backup

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.HKDFParameters

/** A backup that can't be opened: the passphrase is wrong, or it isn't (or no longer is) a whole SlopBuddy backup. */
sealed class BackupError(message: String) : IOException(message) {
    class NotABackup : BackupError("not a SlopBuddy backup")
    class TooNew : BackupError("made by a newer SlopBuddy")
    class WrongPassphrase : BackupError("wrong passphrase")
    class Damaged : BackupError("damaged or cut short")
}

/** The file was fine, but saving what it held failed partway (a full disk, a locked phone). Restoring again picks up the rest. */
class RestoreInterrupted(cause: Throwable) : IOException("restore stopped partway", cause)

/** Argon2id cost: 64 MiB, three passes, one lane (decision 39). Tests use less. */
data class KdfParams(val memoryKiB: Int = 65_536, val iterations: Int = 3, val parallelism: Int = 1)

/**
 * The backup file format, version 1 (decision 39). Only standard parts:
 *
 * - **Passphrase to key:** Argon2id (Bouncy Castle's lightweight API) with
 *   [KdfParams] and a random 16-byte salt gives a 32-byte master key.
 * - **Per file:** HKDF-SHA256 of the master key with a random 16-byte file
 *   salt gives this file's AES-256 key, so automatic backups made with one
 *   saved master key never share a key between files.
 * - **Content:** AES-256-GCM from the platform, in 64 KiB chunks. Each
 *   chunk's 12-byte nonce is 7 zero bytes, a 4-byte big-endian counter and
 *   a last-chunk flag (the STREAM construction age also uses); every chunk
 *   authenticates the whole header as associated data. A file cut short,
 *   chunks reordered or dropped, or a changed header all fail to open.
 *
 * Header, the only part not encrypted (51 bytes):
 * `SLOPBAK\0` · version (1) · kdf id (1 = Argon2id) · memory KiB (u32) ·
 * iterations (u32) · parallelism (u8) · Argon2 salt (16) · file salt (16).
 * The chunk size is fixed at 64 KiB and not stored, so a header can't ask
 * a reader for huge buffers.
 */
object BackupCrypto {
    private val MAGIC = "SLOPBAK\u0000".toByteArray(Charsets.US_ASCII)
    const val VERSION: Int = 1
    private const val KDF_ARGON2ID = 1
    const val CHUNK = 64 * 1024
    private const val TAG = 16
    /** Twice what SlopBuddy writes; an app's heap has no room for much more. */
    private const val MAX_MEMORY_KIB = 131_072
    private val random = SecureRandom()

    class Header(val params: KdfParams, val argonSalt: ByteArray, val fileSalt: ByteArray) {
        val bytes: ByteArray by lazy {
            val b = ByteArrayOutputStream()
            DataOutputStream(b).apply {
                write(MAGIC)
                writeByte(VERSION)
                writeByte(KDF_ARGON2ID)
                writeInt(params.memoryKiB)
                writeInt(params.iterations)
                writeByte(params.parallelism)
                write(argonSalt)
                write(fileSalt)
            }
            b.toByteArray()
        }
    }

    /** A passphrase turned into the master key once; reused for automatic backups (decision 39). */
    class MasterKey(val params: KdfParams, val salt: ByteArray, internal val key: ByteArray) {
        override fun toString() = "MasterKey(${params})" // never the key
    }

    fun newSalt(): ByteArray = ByteArray(16).also(random::nextBytes)

    fun derive(passphrase: String, params: KdfParams = KdfParams(), salt: ByteArray = newSalt()): MasterKey {
        val out = ByteArray(32)
        Argon2BytesGenerator().apply {
            init(
                Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withSalt(salt)
                    .withMemoryAsKB(params.memoryKiB)
                    .withIterations(params.iterations)
                    .withParallelism(params.parallelism)
                    .build(),
            )
            generateBytes(passphrase.toByteArray(Charsets.UTF_8), out)
        }
        return MasterKey(params, salt, out)
    }

    private fun fileKey(master: MasterKey, header: Header): SecretKeySpec {
        val out = ByteArray(32)
        HKDFBytesGenerator(SHA256Digest()).apply {
            init(HKDFParameters(master.key, header.fileSalt, "slopbuddy backup v1".toByteArray()))
            generateBytes(out, 0, out.size)
        }
        return SecretKeySpec(out, "AES")
    }

    /** Writes the header, then encrypts everything written; [OutputStream.close] seals the last chunk, so close only a complete file. */
    fun encrypt(out: OutputStream, master: MasterKey): OutputStream {
        val header = Header(master.params, master.salt, newSalt())
        out.write(header.bytes)
        return EncryptingStream(out, fileKey(master, header), header.bytes)
    }

    /** Reads and checks the header; refuses settings no SlopBuddy writes, so a crafted file can't use up the app's memory. */
    fun readHeader(input: InputStream): Header {
        val d = DataInputStream(input)
        val magic = ByteArray(MAGIC.size)
        try {
            d.readFully(magic)
            if (!magic.contentEquals(MAGIC)) throw BackupError.NotABackup()
            val version = d.readUnsignedByte()
            if (version > VERSION) throw BackupError.TooNew()
            if (version != VERSION || d.readUnsignedByte() != KDF_ARGON2ID) throw BackupError.NotABackup()
            val params = KdfParams(d.readInt(), d.readInt(), d.readUnsignedByte())
            if (params.memoryKiB !in 8_192..MAX_MEMORY_KIB || params.iterations !in 1..10 || params.parallelism !in 1..4) throw BackupError.NotABackup()
            val argonSalt = ByteArray(16).also(d::readFully)
            val fileSalt = ByteArray(16).also(d::readFully)
            return Header(params, argonSalt, fileSalt)
        } catch (e: EOFException) {
            throw BackupError.NotABackup()
        }
    }

    /** Decrypts what follows the header. A wrong passphrase fails on the first chunk; damage anywhere fails where it is. */
    fun decrypt(input: InputStream, header: Header, master: MasterKey): InputStream =
        DecryptingStream(input, fileKey(master, header), header.bytes)

    internal fun nonce(counter: Long, last: Boolean): ByteArray {
        check(counter in 0..0xFFFF_FFFFL) { "backup too large" }
        return ByteBuffer.allocate(12).apply {
            position(7)
            putInt(counter.toInt())
            put(if (last) 1 else 0)
        }.array()
    }

    private class EncryptingStream(out: OutputStream, private val key: SecretKeySpec, private val aad: ByteArray) : FilterOutputStream(out) {
        private val buffer = ByteArray(CHUNK)
        private var filled = 0
        private var counter = 0L
        private var closed = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                // A full chunk is sealed only once more data comes, so the last one is always flagged.
                if (filled == CHUNK) seal(last = false)
                val n = minOf(left, CHUNK - filled)
                System.arraycopy(b, o, buffer, filled, n)
                filled += n
                o += n
                left -= n
            }
        }

        private fun seal(last: Boolean) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG * 8, nonce(counter++, last)))
            cipher.updateAAD(aad)
            out.write(cipher.doFinal(buffer, 0, filled))
            filled = 0
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            seal(last = true)
            out.close()
        }
    }

    private class DecryptingStream(input: InputStream, private val key: SecretKeySpec, private val aad: ByteArray) : InputStream() {
        private val input = PushbackInputStream(input, 1)
        private val sealed = ByteArray(CHUNK + TAG)
        private var plain = ByteArray(0)
        private var pos = 0
        private var counter = 0L
        private var done = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos == plain.size) {
                if (done) return -1
                next()
            }
            val n = minOf(len, plain.size - pos)
            System.arraycopy(plain, pos, b, off, n)
            pos += n
            return n
        }

        private fun next() {
            var n = 0
            while (n < sealed.size) {
                val r = input.read(sealed, n, sealed.size - n)
                if (r == -1) break
                n += r
            }
            // A short chunk is the last; a full one is the last only if nothing follows it.
            val last = n < sealed.size || input.read().let { if (it != -1) input.unread(it); it == -1 }
            if (n < TAG) throw if (counter == 0L) BackupError.NotABackup() else BackupError.Damaged()
            plain = try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG * 8, nonce(counter, last)))
                cipher.updateAAD(aad)
                cipher.doFinal(sealed, 0, n)
            } catch (e: GeneralSecurityException) {
                throw if (counter == 0L) BackupError.WrongPassphrase() else BackupError.Damaged()
            }
            counter++
            pos = 0
            done = last
        }
    }
}
