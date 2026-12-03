package com.app.aisheildme.namtran.tier2_vault.gateway

import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestDomain
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConsentRuleEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VaultGatewayTest {

    private lateinit var db: AppDatabase
    private lateinit var gateway: VaultGateway
    private var userId = 0L

    @Before fun setUp() = runTest {
        db = newVaultDb()
        gateway = RoomVaultGateway(db.coreDao())
        userId = db.coreDao().insertUser(IndividualUserEntity(external_user_uuid = "u1", first_name = "Ada", last_name = "Lovelace"))
    }

    @After fun tearDown() = db.close()

    private suspend fun rule(
        category: String,
        from: String,
        to: String? = null,
        allow: Boolean = true,
        domain: VaultDomain = VaultDomain.INSURANCE,
        agent: String? = null,
    ) = db.coreDao().insertConsentRule(
        ConsentRuleEntity(
            user_id = userId,
            domain_name = domain,
            data_category = category,
            allow_share = allow,
            effective_from = from,
            effective_to = to,
            agent_code = agent,
        ),
    )

    @Test fun category_codes_are_unique_and_round_trip() {
        val codes = DataCategory.entries.map { it.code }
        assertEquals(codes.size, codes.toSet().size)
        DataCategory.entries.forEach { assertEquals(it, DataCategory.fromCode(it.code)) }
        assertNull(DataCategory.fromCode("health.dreams"))
    }

    @Test fun every_domain_has_categories_and_identity_applies_everywhere() {
        VaultDomain.entries.forEach { domain ->
            assertTrue(DataCategory.IDENTITY_NAME in DataCategory.forDomain(domain))
        }
        assertTrue(DataCategory.INSURANCE_MEMBER_ID in DataCategory.forDomain(VaultDomain.INSURANCE))
        assertFalse(DataCategory.INSURANCE_MEMBER_ID in DataCategory.forDomain(VaultDomain.BANKING))
    }

    @Test fun active_consent_respects_effective_window_and_latest_rule() = runTest {
        rule("insurance.member_id", from = "2026-01-01 00:00:00", allow = false)
        rule("insurance.member_id", from = "2026-06-01 00:00:00", allow = true)
        rule("insurance.claims", from = "2026-01-01 00:00:00", to = "2026-03-01 00:00:00")
        rule("insurance.policy", from = "2027-01-01 00:00:00")
        rule("insurance.unknown_future_code", from = "2026-01-01 00:00:00")
        rule("identity.name", from = "2026-01-01 00:00:00", domain = VaultDomain.BANKING)

        val active = gateway.activeConsent(userId, VaultDomain.INSURANCE, at = "2026-11-21 12:00:00")

        assertEquals(setOf(DataCategory.INSURANCE_MEMBER_ID), active.keys)
        assertTrue(active.getValue(DataCategory.INSURANCE_MEMBER_ID).allowShare)

        val earlier = gateway.activeConsent(userId, VaultDomain.INSURANCE, at = "2026-02-01 00:00:00")
        assertFalse(earlier.getValue(DataCategory.INSURANCE_MEMBER_ID).allowShare)
        assertTrue(DataCategory.INSURANCE_CLAIMS in earlier)
    }

    @Test fun a_rule_for_one_agent_wins_for_that_agent_only() = runTest {
        rule("insurance.member_id", from = "2026-06-01 00:00:00", allow = true)
        rule("insurance.member_id", from = "2026-01-01 00:00:00", allow = false, agent = "INSURANCE")
        rule("insurance.claims", from = "2026-01-01 00:00:00", allow = true, agent = "BANKING")
        val at = "2026-11-21 12:00:00"

        // The agent's own rule wins even though the domain-wide one is newer.
        val insurance = gateway.activeConsent(userId, VaultDomain.INSURANCE, at = at, agentCode = "INSURANCE")
        assertFalse(insurance.getValue(DataCategory.INSURANCE_MEMBER_ID).allowShare)
        assertFalse("Another agent's rule never applies", DataCategory.INSURANCE_CLAIMS in insurance)

        val anyAgent = gateway.activeConsent(userId, VaultDomain.INSURANCE, at = at)
        assertTrue(anyAgent.getValue(DataCategory.INSURANCE_MEMBER_ID).allowShare)
        assertEquals(setOf(DataCategory.INSURANCE_MEMBER_ID), anyAgent.keys)

        val banking = gateway.activeConsent(userId, VaultDomain.INSURANCE, at = at, agentCode = "BANKING")
        assertTrue(banking.getValue(DataCategory.INSURANCE_MEMBER_ID).allowShare)
        assertTrue(banking.getValue(DataCategory.INSURANCE_CLAIMS).allowShare)
    }

    @Test fun decisions_are_recorded_newest_first() = runTest {
        gateway.recordDecision(
            AiRequestLogEntity(
                user_id = userId, request_domain = AiRequestDomain.INSURANCE, requested_data = "insurance.member_id",
                ai_decision = AiDecision.MINIMIZE, created_at = "2026-11-01 00:00:00",
            ),
        )
        gateway.recordDecision(
            AiRequestLogEntity(
                user_id = userId, request_domain = AiRequestDomain.INSURANCE, requested_data = "insurance.claims",
                ai_decision = AiDecision.ASK_USER, created_at = "2026-11-02 00:00:00",
            ),
        )

        assertEquals(listOf(AiDecision.ASK_USER, AiDecision.MINIMIZE), gateway.decisions(userId).map { it.ai_decision })
    }
}
