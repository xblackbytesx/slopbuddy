// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Seals and opens secrets bound to an owner id. */
interface SecretCodec {
    fun seal(plain: ByteArray, aad: String): ByteArray
    fun open(sealed: ByteArray, aad: String): ByteArray
}

/**
 * Seals secrets (agent keys) with AES-256-GCM under a key that never leaves
 * this phone's Keystore (decision 8):
 *
 * - StrongBox when the phone has one, the TEE otherwise.
 * - Usable only while the phone is unlocked, so a stolen, locked phone
 *   cannot be made to decrypt them.
 * - Each secret is bound to its owner with associated data ([aad], the
 *   agent id), so a sealed key copied onto another agent does not open.
 *
 * Wire format: version byte, 12-byte IV, ciphertext + 16-byte tag.
 */
class SecretBox(private val alias: String = "slopbuddy.secrets.v1") : SecretCodec {

    /** Throws [SecretUnavailable] when the Keystore can't make or use its key (the phone is locked, for one). */
    override fun seal(plain: ByteArray, aad: String): ByteArray = keystore {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad.toByteArray())
        val iv = cipher.iv
        check(iv.size == IV_BYTES)
        val sealed = cipher.doFinal(plain)
        byteArrayOf(VERSION) + iv + sealed
    }

    /** Throws [SecretUnavailable] when the key is gone (Keystore cleared) or the data was tampered with. */
    override fun open(sealed: ByteArray, aad: String): ByteArray {
        if (sealed.size < 1 + IV_BYTES + 16 || sealed[0] != VERSION) throw SecretUnavailable("unknown format")
        return keystore {
            val key = existingKey() ?: throw SecretUnavailable("key missing")
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 1, IV_BYTES))
            cipher.updateAAD(aad.toByteArray())
            cipher.doFinal(sealed, 1 + IV_BYTES, sealed.size - 1 - IV_BYTES)
        }
    }

    /** Every way the Keystore fails, as one [SecretUnavailable]. */
    private inline fun <T> keystore(block: () -> T): T = try {
        block()
    } catch (e: GeneralSecurityException) {
        // A key that exists but can't be used now: the phone is locked. A bad tag never gets better.
        throw SecretUnavailable(e.javaClass.simpleName, temporary = e is InvalidKeyException && e !is KeyPermanentlyInvalidatedException)
    } catch (e: ProviderException) {
        throw SecretUnavailable(e.javaClass.simpleName, temporary = true)
    }

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun existingKey(): SecretKey? = (keyStore().getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey

    @Synchronized
    private fun key(): SecretKey = existingKey() ?: generate(strongBox = true)

    private fun generate(strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .setUnlockedDeviceRequired(true)
            .setIsStrongBoxBacked(strongBox)
            .build()
        return try {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
                init(spec)
                generateKey()
            }
        } catch (e: ProviderException) {
            // No StrongBox, or one that refuses (StrongBoxUnavailableException is one of these).
            if (!strongBox) throw e
            generate(strongBox = false)
        }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val VERSION: Byte = 1
    }
}

/** [temporary]: may work again once the phone is unlocked; otherwise the key has to be entered again. */
class SecretUnavailable(reason: String, val temporary: Boolean = false) : Exception(reason)
