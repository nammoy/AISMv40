package com.app.aisheildme.namtran.tier3_negotiator.policy

import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestDomain
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConsentRuleEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConsentStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomVaultGateway
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PolicyGateTest {

    private lateinit var db: AppDatabase
    private var userId = 0L

    @Before fun setUp() = runTest {
        db = newVaultDb()
        userId = db.coreDao().insertUser(IndividualUserEntity(external_user_uuid = "u1", first_name = "Ada", last_name = "Lovelace"))
    }

    @After fun tearDown() = db.close()

    private fun gate(engine: PolicyEngine = PolicyEngine()) = PolicyGate(RoomVaultGateway(db.coreDao()), engine)

    @Test fun every_decision_writes_one_audit_row() = runTest {
        val gate = gate()
        gate.check(PolicyRequest(userId, null, emptySet(), Purpose.LOCAL_ANSWER, taskId = "t1"))
        gate.check(
            PolicyRequest(userId, VaultDomain.PERSONAL_HEALTH, setOf(DataCategory.HEALTH_MEDICATIONS, DataCategory.HEALTH_ALLERGIES), Purpose.LOCAL_ANSWER, taskId = "t2"),
        )

        val rows = db.coreDao().aiRequests(userId)
        assertEquals(2, rows.size)
        val general = rows.single { it.decision_reason!!.startsWith("task=t1") }
        assertEquals(AiRequestDomain.GENERAL, general.request_domain)
        assertEquals(PolicyGate.NO_DATA, general.requested_data)
        assertEquals(AiDecision.APPROVE, general.ai_decision)

        val health = rows.single { it.decision_reason!!.startsWith("task=t2") }
        assertEquals(AiRequestDomain.PERSONAL_HEALTH, health.request_domain)
        assertEquals("health.allergies,health.medications", health.requested_data)
        assertTrue(health.decision_reason!!.contains("LOCAL_ANSWER"))
    }

    @Test fun denied_sharing_is_logged_with_the_destination() = runTest {
        val orgId = db.coreDao().organizationId("Acme Health Plan", OrganizationType.entries.first())
        db.coreDao().insertConsentRule(
            ConsentRuleEntity(user_id = userId, domain_name = VaultDomain.INSURANCE, data_category = "insurance.policy", allow_share = true, effective_from = "2026-01-01 00:00:00"),
        )
        val request = PolicyRequest(
            userId = userId,
            domain = VaultDomain.INSURANCE,
            categories = setOf(DataCategory.INSURANCE_POLICY),
            purpose = Purpose.SHARE_WITH_VENDOR,
            destination = Destination(orgId, ConsentStatus.ACTIVE),
        )

        assertEquals(AiDecision.DENY, gate().check(request).decision)
        // With sharing turned on, the stored consent is read: the rule allows sharing but keeps the
        // default minimum_required_only = 1, so the share is minimized rather than denied.
        assertEquals(AiDecision.MINIMIZE, gate(PolicyEngine(outboundEnabled = true)).check(request).decision)

        val rows = db.coreDao().aiRequests(userId)
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.organization_id == orgId && it.request_domain == AiRequestDomain.INSURANCE })
        assertEquals(setOf(AiDecision.DENY, AiDecision.MINIMIZE), rows.map { it.ai_decision }.toSet())
    }

    @Test fun every_vault_domain_maps_to_an_audit_domain() {
        VaultDomain.entries.forEach { assertEquals(it.name, it.toAiRequestDomain().name) }
        assertEquals(AiRequestDomain.GENERAL, (null as VaultDomain?).toAiRequestDomain())
    }
}
