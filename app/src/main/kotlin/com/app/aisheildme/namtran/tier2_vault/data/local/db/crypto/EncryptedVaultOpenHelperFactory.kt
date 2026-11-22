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

        // CREATE_IF_NECESSARY: ATTACH inherits these open flags, and must be allowed to create the target file.
        val plain = SQLiteDatabase.openDatabase(
            db.path, "", null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
            null as SQLiteDatabaseHook?,
        )
        val version = try {
            // Room leaves the file in WAL mode, which gives this handle a pool of connections and lets
            // read-only statements (the SELECT below) run on a connection that never saw the ATTACH.
            // Leaving WAL checkpoints the log and pins every statement to the single primary connection.
            plain.disableWriteAheadLogging()
            val v = plain.version
            plain.execSQL("ATTACH DATABASE '${target.path.sqlQuoted()}' AS encrypted KEY '${passphrase.sqlQuoted()}'")
            // A query (not rawExecSQL) so the SELECT is actually stepped and the export runs.
            plain.rawQuery("SELECT sqlcipher_export('encrypted')", null).use { it.moveToFirst() }
            plain.execSQL("DETACH DATABASE encrypted")
            v
        } finally {
            plain.close()
        }

        // Carry over the schema version, then verify the copy opens with the key before touching the original.
        val copy = SQLiteDatabase.openDatabase(target.path, passphrase, null, SQLiteDatabase.OPEN_READWRITE, null as SQLiteDatabaseHook?)
        try {
            copy.version = version
            check(copy.version == version) { "Encrypted vault copy has version ${copy.version}, expected $version" }
        } finally {
            copy.close()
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
