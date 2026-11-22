package com.app.aisheildme.namtran.tier2_vault.data.local.db.crypto

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File

/** The vault file is encrypted but its key is gone (e.g. app data partially cleared). */
class VaultKeyLostException(message: String) : IllegalStateException(message)

/**
 * Room open-helper factory that stores the vault with SQLCipher (AES-256, encrypted pages).
 *
 * Work is deferred to the first real database access, which Room performs off the main thread:
 * load the native library, finish any interrupted conversion, convert an existing plaintext
 * database in place (existing installs), then open with the Keystore-protected passphrase.
 */
class EncryptedVaultOpenHelperFactory(
    private val context: Context,
    private val keys: VaultKeyProvider,
) : SupportSQLiteOpenHelper.Factory {

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        LazyHelper(configuration)

    private inner class LazyHelper(
        private val configuration: SupportSQLiteOpenHelper.Configuration,
    ) : SupportSQLiteOpenHelper {

        @Volatile
        private var pendingWal: Boolean? = null

        private val delegateLazy = lazy {
            loadNativeLibrary()
            configuration.name?.let { prepareFile(context.getDatabasePath(it)) }
            SupportOpenHelperFactory(keys.passphrase()).create(configuration).also { helper ->
                pendingWal?.let(helper::setWriteAheadLoggingEnabled)
            }
        }
        private val delegate by delegateLazy

        override val databaseName: String? get() = configuration.name

        override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
            if (delegateLazy.isInitialized()) delegate.setWriteAheadLoggingEnabled(enabled) else pendingWal = enabled
        }

        override val writableDatabase: SupportSQLiteDatabase get() = delegate.writableDatabase
        override val readableDatabase: SupportSQLiteDatabase get() = delegate.readableDatabase

        override fun close() {
            if (delegateLazy.isInitialized()) delegate.close()
        }
    }

    private fun prepareFile(db: File) {
        VaultFileMigration.recoverInterruptedSwap(db)
        when {
            VaultFileMigration.isPlaintext(db) -> encryptInPlace(db)
            VaultFileMigration.isEncrypted(db) && !keys.hasKey() ->
                throw VaultKeyLostException("The vault database is encrypted but its key is missing")
        }
    }

    /** Copies the plaintext database into an encrypted file with `sqlcipher_export`, then swaps it in. */
    private fun encryptInPlace(db: File) {
        val passphrase = String(keys.passphrase(), Charsets.US_ASCII)
        val target = VaultFileMigration.encryptingFile(db)
        target.delete()

        val plain = SQLiteDatabase.openDatabase(db.path, "", null, SQLiteDatabase.OPEN_READWRITE, null as SQLiteDatabaseHook?)
        val version = try {
            val v = plain.version
            plain.rawExecSQL("ATTACH DATABASE '${target.path.sqlQuoted()}' AS encrypted KEY '${passphrase.sqlQuoted()}'")
            plain.rawExecSQL("SELECT sqlcipher_export('encrypted')")
            plain.rawExecSQL("PRAGMA encrypted.user_version = $v")
            plain.rawExecSQL("DETACH DATABASE encrypted")
            v
        } finally {
            plain.close()
        }

        // Verify the copy opens with the key and kept the schema version before touching the original.
        val verify = SQLiteDatabase.openDatabase(target.path, passphrase, null, SQLiteDatabase.OPEN_READONLY, null as SQLiteDatabaseHook?)
        try {
            check(verify.version == version) { "Encrypted vault copy has version ${verify.version}, expected $version" }
        } finally {
            verify.close()
        }

        VaultFileMigration.swapIn(db, target)
    }

    private fun String.sqlQuoted() = replace("'", "''")

    private companion object {
        @Volatile
        private var libraryLoaded = false

        @Synchronized
        fun loadNativeLibrary() {
            if (!libraryLoaded) {
                System.loadLibrary("sqlcipher")
                libraryLoaded = true
            }
        }
    }
}
