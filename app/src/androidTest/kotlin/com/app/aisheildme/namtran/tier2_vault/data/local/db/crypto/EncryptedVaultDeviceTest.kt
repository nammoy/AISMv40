package com.app.aisheildme.namtran.tier2_vault.data.local.db.crypto

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs the real SQLCipher native library and Android Keystore on a device.
 * Uses its own throwaway database names; the app's real vault file is never opened.
 */
@RunWith(AndroidJUnit4::class)
class EncryptedVaultDeviceTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val keys = KeystoreVaultKeyProvider(context)
    private val names = listOf(FRESH, PLAIN)

    @Before fun clean() = names.forEach(::deleteAll)
    @After fun cleanAfter() = names.forEach(::deleteAll)

    private fun deleteAll(name: String) {
        context.deleteDatabase(name)
        val db = context.getDatabasePath(name)
        listOf(VaultFileMigration.backupFile(db), VaultFileMigration.encryptingFile(db)).forEach { it.delete() }
    }

    private fun encrypted(name: String) =
        Room.databaseBuilder(context, AppDatabase::class.java, name)
            .openHelperFactory(EncryptedVaultOpenHelperFactory(context, keys))
            .addCallback(AppDatabase.CreateCallback)
            .build()

    private fun file(name: String): File = context.getDatabasePath(name)

    @Test fun fresh_vault_is_encrypted_and_reopens_with_the_keystore_key() = runBlocking {
        encrypted(FRESH).use { db ->
            db.coreDao().insertUser(IndividualUserEntity(external_user_uuid = "fresh", first_name = "Ada", last_name = "Lovelace"))
        }
        assertTrue("file must not be plaintext SQLite", VaultFileMigration.isEncrypted(file(FRESH)))
        assertFalse(file(FRESH).readBytes().decodeToString(throwOnInvalidSequence = false).contains("Lovelace"))

        encrypted(FRESH).use { db ->
            assertEquals("Ada", db.coreDao().userByExternalId("fresh")?.first_name)
        }
    }

    @Test fun wrong_key_cannot_open_the_vault() = runBlocking {
        encrypted(FRESH).use { db ->
            db.coreDao().insertUser(IndividualUserEntity(external_user_uuid = "x", first_name = "A", last_name = "B"))
        }
        val wrong = Room.databaseBuilder(context, AppDatabase::class.java, FRESH)
            .openHelperFactory(SupportOpenHelperFactory("not-the-key".toByteArray()))
            .build()
        try {
            wrong.coreDao().userByExternalId("x")
            fail("Opening with the wrong key must fail")
        } catch (expected: Exception) {
            // SQLCipher reports "file is not a database".
        } finally {
            wrong.close()
        }
    }

    @Test fun existing_plaintext_vault_is_converted_in_place_without_data_loss() = runBlocking {
        // Build an unencrypted v5 vault the way the app did before Phase 0.
        Room.databaseBuilder(context, AppDatabase::class.java, PLAIN)
            .addCallback(AppDatabase.CreateCallback)
            .build()
            .use { db ->
                repeat(3) { i ->
                    db.coreDao().insertUser(IndividualUserEntity(external_user_uuid = "u$i", first_name = "User$i", last_name = "Plain"))
                }
            }
        assertTrue(VaultFileMigration.isPlaintext(file(PLAIN)))

        encrypted(PLAIN).use { db ->
            (0 until 3).forEach { i -> assertEquals("User$i", db.coreDao().userByExternalId("u$i")?.first_name) }
            val sql = db.openHelper.writableDatabase
            sql.query("PRAGMA user_version").use { it.moveToFirst(); assertEquals(5, it.getInt(0)) }
            // Seed rows and CHECK triggers survived the export.
            sql.query("SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger'").use { it.moveToFirst(); assertTrue(it.getInt(0) > 0) }
        }

        val db = file(PLAIN)
        assertTrue(VaultFileMigration.isEncrypted(db))
        assertFalse(VaultFileMigration.backupFile(db).exists())
        assertFalse(VaultFileMigration.encryptingFile(db).exists())
    }

    private inline fun <T> AppDatabase.use(block: (AppDatabase) -> T): T = try { block(this) } finally { close() }

    private companion object {
        const val FRESH = "phase0_device_test_fresh.db"
        const val PLAIN = "phase0_device_test_plain.db"
    }
}
