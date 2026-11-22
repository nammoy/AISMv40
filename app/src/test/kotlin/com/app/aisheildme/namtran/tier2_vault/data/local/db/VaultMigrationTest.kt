package com.app.aisheildme.namtran.tier2_vault.data.local.db

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Migration tests: every historical version must upgrade to LATEST, keep existing rows, match the
 * Room entity schema exactly (runMigrationsAndValidate), and end up identical to a fresh install
 * (same tables, indexes, triggers and seed rows).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VaultMigrationTest {

    private val dbName = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
    )

    @Test
    fun v1_createsCheckInSummaries() {
        helper.createDatabase(dbName, 1).use { db ->
            insertV1Summary(db)
            assertEquals(1, count(db, "SELECT COUNT(*) FROM checkin_ai_summaries"))
        }
    }

    @Test
    fun migrate1ToLatest_preservesCheckInSummaries() {
        helper.createDatabase(dbName, 1).use { insertV1Summary(it) }

        helper.runMigrationsAndValidate(dbName, LATEST, true).use { db ->
            db.query("SELECT id, summary_text, patient_name FROM checkin_ai_summaries").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("s1", c.getString(0))
                assertEquals("summary", c.getString(1))
                assertEquals("Pat", c.getString(2))
                assertEquals(1, c.count)
            }
        }
    }

    @Test
    fun migrateStepByStep_eachVersionValidates() {
        helper.createDatabase(dbName, 1).use { insertV1Summary(it) }
        for (version in 2..LATEST) {
            helper.runMigrationsAndValidate(dbName, version, true).close()
        }
        helper.runMigrationsAndValidate(dbName, LATEST, true).use { db ->
            assertEquals(1, count(db, "SELECT COUNT(*) FROM checkin_ai_summaries"))
        }
    }

    @Test
    fun migratedDatabase_matchesFreshInstall() {
        helper.createDatabase(dbName, 1).close()
        val migrated = helper.runMigrationsAndValidate(dbName, LATEST, true).use { snapshot(it) }

        val fresh = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java,
        ).addCallback(AppDatabase.CreateCallback).allowMainThreadQueries().build()
        val freshSnapshot = snapshot(fresh.openHelper.writableDatabase)
        fresh.close()

        assertEquals(freshSnapshot.objects, migrated.objects)
        assertEquals(freshSnapshot.seedCounts, migrated.seedCounts)
        assertTrue("expected CHECK triggers", migrated.objects.any { it.startsWith("trigger:chk_") })
    }

    // ------------------------------------------------------------------ helpers

    private data class Snapshot(val objects: Set<String>, val seedCounts: Map<String, Int>)

    private fun snapshot(db: SupportSQLiteDatabase): Snapshot {
        val objects = db.query(
            """SELECT type, name FROM sqlite_master
               WHERE type IN ('table','index','trigger')
                 AND name NOT LIKE 'sqlite_%' AND name NOT IN ('room_master_table','android_metadata')""",
        ).use { c -> buildSet { while (c.moveToNext()) add("${c.getString(0)}:${c.getString(1)}") } }
        val tables = objects.filter { it.startsWith("table:") }.map { it.removePrefix("table:") }
        val seeds = SEED_TABLES.filter { it in tables }.associateWith { count(db, "SELECT COUNT(*) FROM $it") }
        return Snapshot(objects, seeds)
    }

    private fun count(db: SupportSQLiteDatabase, sql: String): Int =
        db.query(sql).use { it.moveToFirst(); it.getInt(0) }

    private fun insertV1Summary(db: SupportSQLiteDatabase) {
        db.execSQL(
            """INSERT INTO checkin_ai_summaries
               (id, created_at, summary_text, patient_name, clinic_name, appointment_type, reason_for_visit, device_label)
               VALUES ('s1', 1700000000000, 'summary', 'Pat', 'Clinic', 'Visit', 'Checkup', 'Pixel')""",
        )
    }

    companion object {
        const val LATEST = 5

        val SEED_TABLES = listOf(
            "fhir_resource_type", "credit_bureau", "credit_score_model", "credit_account_type",
            "credit_factor", "insurance_policy_type", "insurance_coverage_category",
        )
    }
}
