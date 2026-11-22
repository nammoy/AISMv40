package com.app.aisheildme.namtran.tier2_vault.data.local.db.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** Supplies the SQLCipher passphrase for the vault database. */
interface VaultKeyProvider {
    /** True when a passphrase has already been created on this device. */
    fun hasKey(): Boolean

    /** Returns the passphrase, creating it on first use. Callers get a fresh copy each time. */
    fun passphrase(): ByteArray
}

/**
 * Random 256-bit passphrase, wrapped (AES-256-GCM) by a non-exportable Android Keystore key and
 * stored in `noBackupFilesDir`, so it never leaves the device and is never backed up.
 *
 * The passphrase is the hex text of the random bytes. SQLCipher derives its page key from it, and
 * the same text can be used in `ATTACH ... KEY '<hex>'` during the plaintext migration.
 */
@Singleton
class KeystoreVaultKeyProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) : VaultKeyProvider {

    private val keyFile: File get() = File(context.noBackupFilesDir, KEY_FILE)

    override fun hasKey(): Boolean = keyFile.exists()

    @Synchronized
    override fun passphrase(): ByteArray {
        val file = keyFile
        if (file.exists()) return unwrap(file.readBytes())

        val passphrase = ByteArray(32).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
            .toByteArray(Charsets.US_ASCII)
        val tmp = File(file.parentFile, "$KEY_FILE.tmp")
        tmp.writeBytes(wrap(passphrase))
        check(tmp.renameTo(file)) { "Could not store the vault key" }
        return passphrase
    }

    private fun masterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(MASTER_KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    MASTER_KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    /** Format: [iv length: 1 byte][iv][ciphertext + GCM tag]. */
    private fun wrap(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, masterKey()) }
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    private fun unwrap(blob: ByteArray): ByteArray {
        val ivLength = blob[0].toInt()
        val iv = blob.copyOfRange(1, 1 + ivLength)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(128, iv))
        }
        return cipher.doFinal(blob, 1 + ivLength, blob.size - 1 - ivLength)
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val MASTER_KEY_ALIAS = "aism_vault_db_master"
        const val KEY_FILE = "vault_db.key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
