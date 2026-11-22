package com.app.aisheildme.namtran.tier2_vault.data.local.db.crypto

import java.io.File

/**
 * File-level steps of the one-time plaintext → SQLCipher conversion. Kept free of SQLCipher so it
 * can be unit-tested on the JVM; the actual export lives in [EncryptedVaultOpenHelperFactory].
 *
 * Swap order (crash-safe at every step):
 *  1. export to `<db>.encrypting`
 *  2. rename `<db>` → `<db>.plaintext-backup`
 *  3. rename `<db>.encrypting` → `<db>`
 *  4. delete the backup and stale plaintext WAL/SHM/journal files
 * [recoverInterruptedSwap] finishes or rolls back a swap that was cut off between steps.
 */
object VaultFileMigration {

    private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    fun encryptingFile(db: File) = File(db.path + ".encrypting")
    fun backupFile(db: File) = File(db.path + ".plaintext-backup")
    private fun sidecars(db: File) = listOf("-wal", "-shm", "-journal").map { File(db.path + it) }

    /** True when [db] is an unencrypted SQLite file (SQLCipher files start with random salt). */
    fun isPlaintext(db: File): Boolean {
        if (!db.isFile || db.length() < SQLITE_HEADER.size) return false
        val head = ByteArray(SQLITE_HEADER.size)
        db.inputStream().use { input -> if (input.read(head) != head.size) return false }
        return head.contentEquals(SQLITE_HEADER)
    }

    /** True when [db] holds data that is not plaintext SQLite, i.e. it needs the vault key. */
    fun isEncrypted(db: File): Boolean = db.isFile && db.length() > 0 && !isPlaintext(db)

    fun recoverInterruptedSwap(db: File) {
        val backup = backupFile(db)
        val encrypting = encryptingFile(db)
        when {
            // Cut off after step 2: the encrypted copy was complete, finish the swap.
            backup.exists() && !db.exists() && encrypting.exists() -> {
                check(encrypting.renameTo(db)) { "Could not finish vault encryption" }
                deletePlaintextLeftovers(db)
            }
            // Cut off after step 2 with no encrypted copy: put the plaintext back.
            backup.exists() && !db.exists() -> check(backup.renameTo(db)) { "Could not restore the vault" }
            // Cut off after step 3: only clean-up is left.
            backup.exists() -> deletePlaintextLeftovers(db)
            // Cut off during step 1: the partial export is discarded and redone.
            else -> encrypting.delete()
        }
    }

    /** Steps 2–4. [encrypted] must already be a verified SQLCipher copy of [db]. */
    fun swapIn(db: File, encrypted: File) {
        sidecars(db).forEach { it.delete() }
        check(db.renameTo(backupFile(db))) { "Could not move the plaintext vault aside" }
        check(encrypted.renameTo(db)) { "Could not move the encrypted vault into place" }
        deletePlaintextLeftovers(db)
    }

    private fun deletePlaintextLeftovers(db: File) {
        backupFile(db).delete()
        sidecars(db).forEach { it.delete() }
    }
}
