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

    @Test
    fun migrate7To8_keepsTasksAndConsentAndAddsHistoryTables() {
        helper.createDatabase(dbName, 7).use { db ->
            db.execSQL("INSERT INTO individual_user (user_id, first_name, last_name) VALUES (1, 'Ada', 'Lovelace')")
            db.execSQL(
                """INSERT INTO consent_rule (user_id, domain_name, data_category, allow_share, minimum_required_only, effective_from)
                   VALUES (1, 'INSURANCE', 'insurance.member_id', 1, 1, '2026-01-01 00:00:00')""",
            )
            db.execSQL(
                """INSERT INTO negotiator_task (task_id, user_id, title, status, context_json, created_at, updated_at)
                   VALUES ('t1', 1, 'Which doctor?', 'WAITING_FOR_USER', '{}', '2026-12-01 00:00:00', '2026-12-01 00:00:00')""",
            )
        }

        helper.runMigrationsAndValidate(dbName, 8, true).use { db ->
            db.query("SELECT allow_share, agent_code FROM consent_rule").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
                assertTrue("Existing rules apply to every agent", c.isNull(1))
            }
            assertEquals(1, count(db, "SELECT COUNT(*) FROM negotiator_task WHERE status = 'WAITING_FOR_USER'"))
            assertEquals(0, count(db, "SELECT COUNT(*) FROM conversation_history"))
            assertEquals(0, count(db, "SELECT COUNT(*) FROM execution_log"))

            db.execSQL("INSERT INTO conversation_history (conversation_id, user_id, task_id, role, text) VALUES ('c1', 1, 't1', 'USER', 'hi')")
            db.execSQL(
                """INSERT INTO execution_log (task_id, agent_code, intent_code, workflow_code, step_no, step_type, status, duration_ms)
                   VALUES ('t1', 'HEALTHCARE', 'HEALTHCARE.LIST_DOCTORS', 'w', 1, 'TOOL', 'OK', 3)""",
            )
            assertRejected(db, "INSERT INTO conversation_history (conversation_id, user_id, role, text) VALUES ('c1', 1, 'SYSTEM', 'x')")
            assertRejected(
                db,
                """INSERT INTO execution_log (task_id, agent_code, intent_code, workflow_code, step_no, step_type, status, duration_ms)
                   VALUES ('t1', 'A', 'A.B', 'w', 1, 'TOOL', 'MAYBE', 0)""",
            )

            // Deleting the task removes its step rows and unlinks its chat turns.
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL("DELETE FROM negotiator_task WHERE task_id = 't1'")
            assertEquals(0, count(db, "SELECT COUNT(*) FROM execution_log"))
            assertEquals(1, count(db, "SELECT COUNT(*) FROM conversation_history WHERE task_id IS NULL"))
        }
    }

    @Test
    fun migrate8To9_keepsBankTransactionsAndAddsTheBanksWords() {
        helper.createDatabase(dbName, 8).use { db ->
            db.execSQL("INSERT INTO individual_user (user_id, first_name, last_name) VALUES (1, 'Ada', 'Lovelace')")
            db.execSQL("INSERT INTO organization (organization_id, organization_name, organization_type) VALUES (1, 'Harbor', 'BANK')")
            db.execSQL(
                """INSERT INTO bank_account (bank_account_id, user_id, organization_id, account_type, masked_account_number)
                   VALUES (1, 1, 1, 'CREDIT_CARD', '****1214')""",
            )
            db.execSQL(
                """INSERT INTO banking_transaction (bank_account_id, transaction_date, transaction_type, description, amount, external_transaction_id)
                   VALUES (1, '2026-11-29', 'DEBIT', 'CORNER COFFEE', -4.5, 'csv:abc')""",
            )
        }
        helper.runMigrationsAndValidate(dbName, 9, true).use { db ->
            db.query("SELECT description, bank_category, bank_type, posted_date FROM banking_transaction").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("CORNER COFFEE", c.getString(0))
                assertTrue(c.isNull(1) && c.isNull(2) && c.isNull(3))
            }
            db.execSQL("UPDATE banking_transaction SET bank_category = 'Food & Drink', bank_type = 'Sale'")
            assertEquals(1, count(db, "SELECT COUNT(*) FROM banking_transaction WHERE bank_category = 'Food & Drink'"))
        }
    }

    @Test
    fun migrate9To10_dropsTheQuickBooksTablesAndKeepsBankRowsPersonal() {
        helper.createDatabase(dbName, 9).use { db ->
            db.execSQL("INSERT INTO individual_user (user_id, first_name, last_name) VALUES (1, 'Ada', 'Lovelace')")
            db.execSQL("INSERT INTO organization (organization_id, organization_name, organization_type) VALUES (1, 'Harbor', 'BANK')")
            db.execSQL("INSERT INTO bank_account (bank_account_id, user_id, organization_id, account_type, masked_account_number) VALUES (1, 1, 1, 'CREDIT_CARD', '****1214')")
            db.execSQL(
                """INSERT INTO banking_transaction (bank_account_id, transaction_date, transaction_type, description, amount, external_transaction_id)
                   VALUES (1, '2026-11-29', 'DEBIT', 'CORNER COFFEE', -4.5, 'csv:abc')""",
            )
            db.execSQL("INSERT INTO qbo_company (qbo_company_id, user_id, realm_id, company_name) VALUES (1, 1, 'file:1:Harbor Lane', 'Harbor Lane')")
        }
        helper.runMigrationsAndValidate(dbName, 10, true).use { db ->
            assertEquals(0, count(db, "SELECT COUNT(*) FROM sqlite_master WHERE name LIKE 'qbo%'"))
            val premiumColumns = db.query("PRAGMA table_info(insurance_premium)").use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
            assertTrue(premiumColumns.toString(), "bank_transaction_id" in premiumColumns && "qbo_transaction_id" !in premiumColumns)

            db.query("SELECT account_use, business_name FROM bank_account").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Existing accounts are personal", "PERSONAL", c.getString(0))
                assertTrue(c.isNull(1))
            }
            db.query("SELECT description, purpose FROM banking_transaction").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("CORNER COFFEE", c.getString(0))
                assertTrue("A transaction follows its account", c.isNull(1))
            }
            db.execSQL("UPDATE bank_account SET account_use = 'BUSINESS', business_name = 'Tran Consulting LLC'")
            db.execSQL("UPDATE banking_transaction SET purpose = 'PERSONAL'")
            assertRejected(db, "UPDATE bank_account SET account_use = 'SHARED'")
            assertRejected(db, "UPDATE banking_transaction SET purpose = 'WORK'")
        }
    }

    @Test
    fun migrate12To13_carriesTheUsersChoicesIntoCategoriesAndRules() {
        helper.createDatabase(dbName, 12).use { db ->
            db.execSQL("INSERT INTO individual_user (user_id, first_name, last_name) VALUES (1, 'Ada', 'Lovelace')")
            db.execSQL("INSERT INTO organization (organization_id, organization_name, organization_type) VALUES (1, 'Harbor', 'BANK')")
            db.execSQL("INSERT INTO bank_account (bank_account_id, user_id, organization_id, account_type, masked_account_number) VALUES (1, 1, 1, 'CHECKING', '****8660')")
            fun txn(id: Int, text: String, purpose: String?, counts: Int?) = db.execSQL(
                """INSERT INTO banking_transaction (banking_transaction_id, bank_account_id, transaction_date, transaction_type, description, amount, purpose, counts_as_spending)
                   VALUES ($id, 1, '2026-11-12', 'DEBIT', '$text', -10.0, ${purpose?.let { "'$it'" } ?: "NULL"}, ${counts ?: "NULL"})""",
            )
            txn(1, "Online Payment To HL", null, 0)
            txn(2, "Corner Bistro", "BUSINESS", 1)
            txn(3, "Green Basket", null, 1)
            txn(4, "Not chosen", "BUSINESS", null)
            db.execSQL("INSERT INTO payee_rule (user_id, payee, purpose, counts_as_spending) VALUES (1, 'Online Payment To HL', NULL, 0), (1, 'Corner Bistro', 'BUSINESS', 1)")
        }
        helper.runMigrationsAndValidate(dbName, 13, true).use { db ->
            assertEquals(5, count(db, "SELECT COUNT(*) FROM txn_category WHERE user_id IS NULL"))
            val got = db.query("SELECT banking_transaction_id, category_id, category_source, category_confirmed FROM banking_transaction ORDER BY 1").use { c ->
                buildList { while (c.moveToNext()) add(listOf(c.getLong(0), if (c.isNull(1)) null else c.getLong(1), c.getString(2), c.getInt(3))) }
            }
            assertEquals(
                "[[1, 4, USER, 1], [2, 2, USER, 1], [3, 1, USER, 1], [4, null, null, 0]]",
                got.toString(),
            )
            val rules = db.query("SELECT match_key, label, created_from, scope_key FROM learned_rule ORDER BY match_key").use { c ->
                buildList { while (c.moveToNext()) add(listOf(c.getString(0), c.getString(1), c.getString(2), c.getString(3))) }
            }
            assertEquals(listOf(listOf("Corner Bistro", "2", "MIGRATED", ""), listOf("Online Payment To HL", "4", "MIGRATED", "")), rules)
            assertRejected(db, "UPDATE banking_transaction SET category_source = 'GUESS'")
            assertRejected(db, "INSERT INTO txn_category (user_id, name, kind) VALUES (1, 'Pets', 'PETS')")
        }
    }

    private fun assertRejected(db: SupportSQLiteDatabase, sql: String) {
        try {
            db.execSQL(sql)
            org.junit.Assert.fail("Expected a CHECK failure for: $sql")
        } catch (e: android.database.SQLException) {
            assertTrue(e.message, e.message!!.contains("CHECK constraint failed"))
        }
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
        const val LATEST = 13

        val SEED_TABLES = listOf(
            "fhir_resource_type", "credit_bureau", "credit_score_model", "credit_account_type",
            "credit_factor", "insurance_policy_type", "insurance_coverage_category", "txn_category",
        )
    }
}
