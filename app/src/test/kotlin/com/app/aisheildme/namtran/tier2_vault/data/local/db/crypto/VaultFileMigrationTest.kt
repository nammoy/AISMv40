package com.app.aisheildme.namtran.tier2_vault.data.local.db.crypto

import com.app.aisheildme.namtran.tier2_vault.data.local.db.crypto.VaultFileMigration.backupFile
import com.app.aisheildme.namtran.tier2_vault.data.local.db.crypto.VaultFileMigration.encryptingFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VaultFileMigrationTest {

    @get:Rule val tmp = TemporaryFolder()

    private val plainBytes = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII) + ByteArray(100) { 1 }
    private val cipherBytes = ByteArray(116) { (it * 37 + 11).toByte() }

    private fun db(): File = File(tmp.root, "checkin_history.db")
    private fun File.sidecar(suffix: String) = File(path + suffix)

    @Test fun detects_plaintext_and_encrypted_files() {
        val db = db()
        assertFalse(VaultFileMigration.isPlaintext(db))
        assertFalse(VaultFileMigration.isEncrypted(db))

        db.writeBytes(plainBytes)
        assertTrue(VaultFileMigration.isPlaintext(db))
        assertFalse(VaultFileMigration.isEncrypted(db))

        db.writeBytes(cipherBytes)
        assertFalse(VaultFileMigration.isPlaintext(db))
        assertTrue(VaultFileMigration.isEncrypted(db))

        db.writeBytes(ByteArray(0))
        assertFalse(VaultFileMigration.isPlaintext(db))
        assertFalse(VaultFileMigration.isEncrypted(db))
    }

    @Test fun swap_replaces_plaintext_and_removes_every_plaintext_leftover() {
        val db = db().apply { writeBytes(plainBytes) }
        db.sidecar("-wal").writeText("plain wal")
        db.sidecar("-shm").writeText("plain shm")
        val encrypted = encryptingFile(db).apply { writeBytes(cipherBytes) }

        VaultFileMigration.swapIn(db, encrypted)

        assertTrue(db.readBytes().contentEquals(cipherBytes))
        assertFalse(encrypted.exists())
        assertFalse(backupFile(db).exists())
        assertFalse(db.sidecar("-wal").exists())
        assertFalse(db.sidecar("-shm").exists())
    }

    @Test fun recovery_discards_a_partial_export() {
        val db = db().apply { writeBytes(plainBytes) }
        encryptingFile(db).writeBytes(cipherBytes.copyOf(10))

        VaultFileMigration.recoverInterruptedSwap(db)

        assertTrue(VaultFileMigration.isPlaintext(db))
        assertFalse(encryptingFile(db).exists())
    }

    @Test fun recovery_finishes_a_swap_cut_off_after_the_plaintext_was_moved_aside() {
        val db = db()
        backupFile(db).writeBytes(plainBytes)
        encryptingFile(db).writeBytes(cipherBytes)

        VaultFileMigration.recoverInterruptedSwap(db)

        assertTrue(db.readBytes().contentEquals(cipherBytes))
        assertFalse(backupFile(db).exists())
        assertFalse(encryptingFile(db).exists())
    }

    @Test fun recovery_restores_plaintext_when_no_encrypted_copy_exists() {
        val db = db()
        backupFile(db).writeBytes(plainBytes)

        VaultFileMigration.recoverInterruptedSwap(db)

        assertTrue(VaultFileMigration.isPlaintext(db))
        assertFalse(backupFile(db).exists())
    }

    @Test fun recovery_cleans_up_after_a_completed_swap() {
        val db = db().apply { writeBytes(cipherBytes) }
        backupFile(db).writeBytes(plainBytes)

        VaultFileMigration.recoverInterruptedSwap(db)

        assertEquals(cipherBytes.size.toLong(), db.length())
        assertFalse(backupFile(db).exists())
    }
}
