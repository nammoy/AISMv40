package com.app.aisheildme.namtran.tier2_vault.data.local.db

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestDomain
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ContactType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserContactMethodEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserDomainRecordLinkEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Referential-integrity + query tests for the core (main user) tables. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoreVaultTest {

    private lateinit var db: AppDatabase
    private val core get() = db.coreDao()

    @Before fun setUp() { db = newVaultDb() }
    @After fun tearDown() = db.close()

    private suspend fun newUser(ext: String = "42") =
        core.insertUser(IndividualUserEntity(external_user_uuid = ext, first_name = "Ada", last_name = "Lovelace"))

    @Test
    fun foreignKeysAreEnforced() {
        assertEquals(1L, db.sql.scalar("PRAGMA foreign_keys"))
        assertConstraintFails("FOREIGN KEY") {
            db.sql.execSQL("INSERT INTO user_contact_method(user_id, contact_type, contact_value) VALUES (999, 'EMAIL', 'x@y.z')")
        }
    }

    @Test
    fun checkTriggersRejectValuesOutsideTheSchemaLists() = runTest {
        val userId = newUser()
        assertConstraintFails("user_contact_method.contact_type") {
            db.sql.execSQL("INSERT INTO user_contact_method(user_id, contact_type, contact_value) VALUES ($userId, 'PAGER', '1')")
        }
        assertConstraintFails("organization.organization_type") {
            db.sql.execSQL("INSERT INTO organization(organization_name, organization_type) VALUES ('Acme', 'SPACESHIP')")
        }
        assertConstraintFails("ai_request_log.ai_decision") {
            db.sql.execSQL(
                "INSERT INTO ai_request_log(user_id, request_domain, requested_data, ai_decision) VALUES ($userId, 'GENERAL', 'x', 'MAYBE')",
            )
        }
        // UPDATE is guarded too.
        val contactId = core.insertContact(UserContactMethodEntity(user_id = userId, contact_type = ContactType.EMAIL, contact_value = "a@b.c"))
        assertConstraintFails("user_contact_method.contact_type") {
            db.sql.execSQL("UPDATE user_contact_method SET contact_type = 'PAGER' WHERE contact_id = $contactId")
        }
        // Valid values pass, including the extra AiRequestDomain.GENERAL.
        core.insertAiRequest(
            AiRequestLogEntity(user_id = userId, request_domain = AiRequestDomain.GENERAL, requested_data = "dob", ai_decision = AiDecision.ASK_USER),
        )
    }

    @Test
    fun defaultsMatchSchema() {
        db.sql.execSQL("INSERT INTO individual_user(first_name, last_name) VALUES ('A', 'B')")
        db.sql.query("SELECT created_at, updated_at FROM individual_user").use { c ->
            c.moveToFirst()
            // CURRENT_TIMESTAMP format, same as VaultTime.now()
            assert(Regex("""\d{4}-\d\d-\d\d \d\d:\d\d:\d\d""").matches(c.getString(0)))
        }
        db.sql.execSQL("INSERT INTO user_address(user_id, address_type, line1, city) VALUES (1, 'HOME', '1 Main', 'Austin')")
        assertEquals("US", db.sql.query("SELECT country_code FROM user_address").use { it.moveToFirst(); it.getString(0) })
    }

    @Test
    fun deletingUserCascadesToOwnedRows() = runTest {
        val userId = newUser()
        val orgId = core.organizationId("Acme Bank", OrganizationType.BANK)
        core.insertContact(UserContactMethodEntity(user_id = userId, contact_type = ContactType.EMAIL, contact_value = "a@b.c"))
        core.insertDomainLink(UserDomainRecordLinkEntity(user_id = userId, domain_name = VaultDomain.BANKING, table_name = "bank_account", record_id = 1))
        core.insertAiRequest(
            AiRequestLogEntity(user_id = userId, organization_id = orgId, request_domain = AiRequestDomain.BANKING, requested_data = "balance", ai_decision = AiDecision.DENY),
        )

        core.deleteUser(userId)

        assertEquals(0L, db.sql.scalar("SELECT COUNT(*) FROM user_contact_method"))
        assertEquals(0L, db.sql.scalar("SELECT COUNT(*) FROM user_domain_record_link"))
        assertEquals(0L, db.sql.scalar("SELECT COUNT(*) FROM ai_request_log"))
        // Organizations are shared reference data, not owned by the user.
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM organization"))
    }

    @Test
    fun organizationIsUniqueOnNameAndType() = runTest {
        val a = core.organizationId("Acme", OrganizationType.BANK)
        val b = core.organizationId("Acme", OrganizationType.BANK)
        val c = core.organizationId("Acme", OrganizationType.RETAILER)
        assertEquals(a, b)
        assert(a != c)
    }

    @Test
    fun contactsAreIdempotentAndPrimaryFirst() = runTest {
        val userId = newUser()
        core.insertContact(UserContactMethodEntity(user_id = userId, contact_type = ContactType.MOBILE, contact_value = "555"))
        core.insertContact(UserContactMethodEntity(user_id = userId, contact_type = ContactType.EMAIL, contact_value = "a@b.c", is_primary = true))
        core.insertContact(UserContactMethodEntity(user_id = userId, contact_type = ContactType.EMAIL, contact_value = "a@b.c", is_primary = true))
        val contacts = core.contacts(userId)
        assertEquals(2, contacts.size)
        assertEquals(ContactType.EMAIL, contacts.first().contact_type)
    }

    @Test
    fun externalIdLookup() = runTest {
        val userId = newUser("srv-7")
        assertEquals(userId, core.userByExternalId("srv-7")?.user_id)
        assertNull(core.userByExternalId("nope"))
        assertConstraintFails("UNIQUE") { newUser("srv-7") }
    }
}
