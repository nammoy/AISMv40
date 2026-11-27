package com.app.aisheildme.namtran.tier3_negotiator.policy

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConsentRuleEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConsentStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.ActiveConsent
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory.CONTACT_EMAIL
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory.FINANCE_TRANSACTIONS
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory.HEALTH_MEDICATIONS
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory.IDENTITY_GOVERNMENT_ID
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory.IDENTITY_NAME
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory.INSURANCE_CLAIMS
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory.INSURANCE_MEMBER_ID
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory.INSURANCE_POLICY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyEngineTest {

    private val phase1 = PolicyEngine()
    private val outbound = PolicyEngine(outboundEnabled = true)

    private val activeInsurer = Destination(organizationId = 7, connectionStatus = ConsentStatus.ACTIVE)

    private fun local(domain: VaultDomain?, vararg categories: DataCategory) =
        PolicyRequest(userId = 1, domain = domain, categories = categories.toSet(), purpose = Purpose.LOCAL_ANSWER)

    private fun share(destination: Destination = activeInsurer, vararg categories: DataCategory) =
        PolicyRequest(
            userId = 1,
            domain = VaultDomain.INSURANCE,
            categories = categories.toSet(),
            purpose = Purpose.SHARE_WITH_VENDOR,
            destination = destination,
        )

    private fun consent(category: DataCategory, allowShare: Boolean, minimumOnly: Boolean = false) =
        category to ActiveConsent(
            category = category,
            allowShare = allowShare,
            minimumRequiredOnly = minimumOnly,
            rule = ConsentRuleEntity(
                user_id = 1,
                domain_name = VaultDomain.INSURANCE,
                data_category = category.code,
                allow_share = allowShare,
                minimum_required_only = minimumOnly,
            ),
        )

    // ---------------------------------------------------------------- request validation

    @Test fun request_without_domain_cannot_name_categories() {
        assertThrows(IllegalArgumentException::class.java) { local(null, IDENTITY_NAME) }
    }

    @Test fun local_answer_cannot_have_a_destination() {
        assertThrows(IllegalArgumentException::class.java) {
            PolicyRequest(1, VaultDomain.INSURANCE, emptySet(), Purpose.LOCAL_ANSWER, activeInsurer)
        }
    }

    @Test fun sharing_needs_a_destination() {
        assertThrows(IllegalArgumentException::class.java) {
            PolicyRequest(1, VaultDomain.INSURANCE, emptySet(), Purpose.SHARE_WITH_VENDOR)
        }
    }

    // ---------------------------------------------------------------- local answers

    @Test fun general_local_answer_is_approved() {
        val d = phase1.decide(local(null), emptyMap())
        assertEquals(AiDecision.APPROVE, d.decision)
        assertTrue(d.allowed.isEmpty() && d.withheld.isEmpty())
    }

    @Test fun local_read_is_approved_without_any_consent_rule() {
        val d = phase1.decide(local(VaultDomain.PERSONAL_HEALTH, HEALTH_MEDICATIONS), emptyMap())
        assertEquals(AiDecision.APPROVE, d.decision)
        assertEquals(setOf(HEALTH_MEDICATIONS), d.allowed)
    }

    @Test fun local_read_withholds_categories_outside_the_domain() {
        val d = phase1.decide(local(VaultDomain.PERSONAL_HEALTH, HEALTH_MEDICATIONS, FINANCE_TRANSACTIONS), emptyMap())
        assertEquals(AiDecision.MINIMIZE, d.decision)
        assertEquals(setOf(HEALTH_MEDICATIONS), d.allowed)
        assertEquals(setOf(FINANCE_TRANSACTIONS), d.withheld)
        assertTrue(d.reason.contains("finance.transactions"))
    }

    @Test fun local_read_of_only_foreign_categories_is_denied() {
        val d = phase1.decide(local(VaultDomain.PERSONAL_HEALTH, FINANCE_TRANSACTIONS), emptyMap())
        assertEquals(AiDecision.DENY, d.decision)
        assertFalse(d.permitsUse)
    }

    // ---------------------------------------------------------------- sharing

    @Test fun phase1_denies_all_sharing_even_with_full_consent() {
        val d = phase1.decide(share(categories = arrayOf(INSURANCE_POLICY)), mapOf(consent(INSURANCE_POLICY, allowShare = true)))
        assertEquals(AiDecision.DENY, d.decision)
        assertEquals(setOf(INSURANCE_POLICY), d.withheld)
        assertTrue(d.allowed.isEmpty())
    }

    @Test fun sharing_needs_an_active_connection() {
        for (status in ConsentStatus.entries - ConsentStatus.ACTIVE) {
            val d = outbound.decide(
                share(Destination(7, status), INSURANCE_POLICY),
                mapOf(consent(INSURANCE_POLICY, allowShare = true)),
            )
            assertEquals("status $status", AiDecision.DENY, d.decision)
        }
    }

    @Test fun no_consent_rule_means_withheld_and_denied() {
        val d = outbound.decide(share(categories = arrayOf(INSURANCE_POLICY)), emptyMap())
        assertEquals(AiDecision.DENY, d.decision)
        assertEquals(setOf(INSURANCE_POLICY), d.withheld)
    }

    @Test fun allow_share_false_withholds_the_category() {
        val d = outbound.decide(share(categories = arrayOf(INSURANCE_POLICY)), mapOf(consent(INSURANCE_POLICY, allowShare = false)))
        assertEquals(AiDecision.DENY, d.decision)
    }

    @Test fun full_consent_is_approved() {
        val d = outbound.decide(
            share(categories = arrayOf(INSURANCE_POLICY, INSURANCE_CLAIMS)),
            mapOf(consent(INSURANCE_POLICY, true), consent(INSURANCE_CLAIMS, true)),
        )
        assertEquals(AiDecision.APPROVE, d.decision)
        assertEquals(setOf(INSURANCE_POLICY, INSURANCE_CLAIMS), d.allowed)
    }

    @Test fun minimum_required_only_gives_minimize() {
        val d = outbound.decide(
            share(categories = arrayOf(INSURANCE_MEMBER_ID)),
            mapOf(consent(INSURANCE_MEMBER_ID, allowShare = true, minimumOnly = true)),
        )
        assertEquals(AiDecision.MINIMIZE, d.decision)
        assertEquals(setOf(INSURANCE_MEMBER_ID), d.allowed)
    }

    @Test fun partly_withheld_gives_minimize() {
        val d = outbound.decide(
            share(categories = arrayOf(INSURANCE_POLICY, INSURANCE_CLAIMS)),
            mapOf(consent(INSURANCE_POLICY, true)),
        )
        assertEquals(AiDecision.MINIMIZE, d.decision)
        assertEquals(setOf(INSURANCE_POLICY), d.allowed)
        assertEquals(setOf(INSURANCE_CLAIMS), d.withheld)
    }

    @Test fun restricted_data_needs_the_users_approval() {
        val d = outbound.decide(
            share(categories = arrayOf(IDENTITY_GOVERNMENT_ID, CONTACT_EMAIL)),
            mapOf(consent(IDENTITY_GOVERNMENT_ID, true), consent(CONTACT_EMAIL, true)),
        )
        assertEquals(AiDecision.ASK_USER, d.decision)
        assertTrue(d.reason.contains("identity.government_id"))
    }

    @Test fun out_of_domain_category_is_withheld_when_sharing() {
        val d = outbound.decide(
            share(categories = arrayOf(INSURANCE_POLICY, HEALTH_MEDICATIONS)),
            mapOf(consent(INSURANCE_POLICY, true), consent(HEALTH_MEDICATIONS, true)),
        )
        assertEquals(AiDecision.MINIMIZE, d.decision)
        assertEquals(setOf(HEALTH_MEDICATIONS), d.withheld)
    }

    @Test fun same_input_always_gives_the_same_decision() {
        val request = share(categories = arrayOf(INSURANCE_POLICY, INSURANCE_CLAIMS))
        val rules = mapOf(consent(INSURANCE_POLICY, true, minimumOnly = true))
        val first = outbound.decide(request, rules)
        repeat(20) { assertEquals(first, outbound.decide(request, rules)) }
    }
}
