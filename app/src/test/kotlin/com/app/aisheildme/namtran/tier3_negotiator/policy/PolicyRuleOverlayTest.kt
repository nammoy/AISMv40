package com.app.aisheildme.namtran.tier3_negotiator.policy

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogPolicyRule
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyScopeType
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PolicyRuleOverlayTest {

    private val request = PolicyRequest(
        userId = 1,
        domain = VaultDomain.DOCTOR,
        categories = setOf(DataCategory.RESERVATION_DETAILS, DataCategory.HEALTH_PROVIDERS),
        purpose = Purpose.LOCAL_ANSWER,
        agentCode = "HEALTHCARE",
        intentCode = "HEALTHCARE.NEXT_APPOINTMENT",
        toolCodes = setOf("vault.health.next_appointment"),
    )

    private fun rule(
        effect: PolicyEffect,
        params: Map<String, JsonPrimitive> = emptyMap(),
        scope: PolicyScopeType = PolicyScopeType.AGENT,
        value: String = "HEALTHCARE",
        enabled: Boolean = true,
    ) = CatalogPolicyRule("r-$effect-$scope-$value", scope, value, effect, JsonObject(params), 0, "because", enabled)

    private val approve = PolicyDecision(AiDecision.APPROVE, "consent", request.categories, emptySet())

    // ---- Each effect ----

    @Test fun deny_withholds_everything() {
        val d = PolicyRuleOverlay.tighten(request, approve, listOf(rule(PolicyEffect.DENY)))
        assertEquals(AiDecision.DENY, d.decision)
        assertTrue(d.allowed.isEmpty())
        assertEquals(request.categories, d.withheld)
        assertTrue(d.reason, d.reason.startsWith("consent [policy rules: r-DENY-AGENT-HEALTHCARE: because]"))
    }

    @Test fun ask_and_minimize_raise_the_decision_but_never_lower_it() {
        assertEquals(AiDecision.ASK_USER, PolicyRuleOverlay.tighten(request, approve, listOf(rule(PolicyEffect.ASK_USER))).decision)
        assertEquals(AiDecision.MINIMIZE, PolicyRuleOverlay.tighten(request, approve, listOf(rule(PolicyEffect.MINIMIZE))).decision)
        val asking = approve.copy(decision = AiDecision.ASK_USER)
        assertEquals(AiDecision.ASK_USER, PolicyRuleOverlay.tighten(request, asking, listOf(rule(PolicyEffect.MINIMIZE))).decision)
    }

    @Test fun withhold_category_moves_one_category_and_denies_when_none_is_left() {
        val providers = mapOf(PolicyRuleOverlay.CATEGORY to JsonPrimitive("health.providers"))
        val d = PolicyRuleOverlay.tighten(request, approve, listOf(rule(PolicyEffect.WITHHOLD_CATEGORY, providers)))
        assertEquals(AiDecision.MINIMIZE, d.decision)
        assertEquals(setOf(DataCategory.RESERVATION_DETAILS), d.allowed)
        assertEquals(setOf(DataCategory.HEALTH_PROVIDERS), d.withheld)

        val reservations = mapOf(PolicyRuleOverlay.CATEGORY to JsonPrimitive("reservation.details"))
        val both = PolicyRuleOverlay.tighten(request, approve, listOf(rule(PolicyEffect.WITHHOLD_CATEGORY, providers), rule(PolicyEffect.WITHHOLD_CATEGORY, reservations)))
        assertEquals(AiDecision.DENY, both.decision)
        assertTrue(both.allowed.isEmpty())
    }

    @Test fun limit_keeps_the_smallest() {
        fun limit(n: Int) = rule(PolicyEffect.LIMIT, mapOf(PolicyRuleOverlay.MAX_RECORDS to JsonPrimitive(n)))
        val d = PolicyRuleOverlay.tighten(request, approve, listOf(limit(5), limit(2), limit(9)))
        assertEquals(2, d.maxRecords)
        assertEquals(AiDecision.APPROVE, d.decision)
    }

    @Test fun a_broken_parameter_denies() {
        val noCategory = PolicyRuleOverlay.tighten(request, approve, listOf(rule(PolicyEffect.WITHHOLD_CATEGORY)))
        assertEquals(AiDecision.DENY, noCategory.decision)
        val badLimit = PolicyRuleOverlay.tighten(request, approve, listOf(rule(PolicyEffect.LIMIT, mapOf(PolicyRuleOverlay.MAX_RECORDS to JsonPrimitive("many")))))
        assertEquals(AiDecision.DENY, badLimit.decision)
    }

    // ---- Scopes ----

    @Test fun rules_apply_only_when_their_scope_matches() {
        val matching = listOf(
            rule(PolicyEffect.DENY, scope = PolicyScopeType.AGENT, value = "HEALTHCARE"),
            rule(PolicyEffect.DENY, scope = PolicyScopeType.INTENT, value = "HEALTHCARE.NEXT_APPOINTMENT"),
            rule(PolicyEffect.DENY, scope = PolicyScopeType.TOOL, value = "vault.health.next_appointment"),
            rule(PolicyEffect.DENY, scope = PolicyScopeType.DOMAIN, value = "DOCTOR"),
            rule(PolicyEffect.DENY, scope = PolicyScopeType.CATEGORY, value = "health.providers"),
        )
        for (r in matching) assertEquals(r.code, AiDecision.DENY, PolicyRuleOverlay.tighten(request, approve, listOf(r)).decision)

        val other = listOf(
            rule(PolicyEffect.DENY, scope = PolicyScopeType.AGENT, value = "BANKING"),
            rule(PolicyEffect.DENY, scope = PolicyScopeType.INTENT, value = "HEALTHCARE.LIST_ALLERGIES"),
            rule(PolicyEffect.DENY, scope = PolicyScopeType.TOOL, value = "vault.health.allergies"),
            rule(PolicyEffect.DENY, scope = PolicyScopeType.DOMAIN, value = "BANKING"),
            rule(PolicyEffect.DENY, scope = PolicyScopeType.CATEGORY, value = "health.allergies"),
            rule(PolicyEffect.DENY, enabled = false),
        )
        assertSame(approve, PolicyRuleOverlay.tighten(request, approve, other))
        assertNull(PolicyRuleOverlay.tighten(request, approve, other).maxRecords)
    }

    // ---- The exit property of 2.0f: an overlay never loosens a decision ----

    @Test fun no_combination_of_rules_ever_loosens_any_core_decision() {
        val categories = request.categories.toList()
        val subsets = (0 until (1 shl categories.size)).map { mask -> categories.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet() }
        val cores = buildList {
            for (decision in AiDecision.entries) for (allowed in subsets) for (max in listOf(null, 0, 1, 3)) {
                add(PolicyDecision(decision, "core", allowed, request.categories - allowed, max))
            }
        }
        val pool = buildList {
            for (effect in PolicyEffect.entries) {
                val params = when (effect) {
                    PolicyEffect.WITHHOLD_CATEGORY -> listOf(
                        mapOf(PolicyRuleOverlay.CATEGORY to JsonPrimitive("health.providers")),
                        mapOf(PolicyRuleOverlay.CATEGORY to JsonPrimitive("reservation.details")),
                        mapOf(PolicyRuleOverlay.CATEGORY to JsonPrimitive("health.allergies")),
                        mapOf(PolicyRuleOverlay.CATEGORY to JsonPrimitive("nonsense")),
                        emptyMap(),
                    )
                    PolicyEffect.LIMIT -> listOf(0, 1, 2, 10, -1).map { mapOf(PolicyRuleOverlay.MAX_RECORDS to JsonPrimitive(it)) } + listOf(emptyMap())
                    else -> listOf(emptyMap())
                }
                for (p in params) {
                    add(rule(effect, p))
                    add(rule(effect, p, PolicyScopeType.CATEGORY, "health.providers"))
                    add(rule(effect, p, PolicyScopeType.AGENT, "BANKING")) // never matches
                }
            }
        }

        // Every single rule, every pair, and random lists of up to 6 rules.
        val random = Random(2026)
        val combos = pool.map { listOf(it) } +
            pool.flatMap { a -> pool.map { b -> listOf(a, b) } } +
            List(3_000) { List(random.nextInt(1, 7)) { pool[random.nextInt(pool.size)] } }

        var checked = 0
        for (core in cores) for (rules in combos) {
            val out = PolicyRuleOverlay.tighten(request, core, rules)
            val what = "core=$core rules=${rules.map { it.code + it.params }}"
            assertTrue("decision loosened: $what -> ${out.decision}", PolicyRuleOverlay.rank(out.decision) >= PolicyRuleOverlay.rank(core.decision))
            assertTrue("a category was allowed: $what", core.allowed.containsAll(out.allowed))
            assertTrue("a category was un-withheld: $what", out.withheld.containsAll(core.withheld))
            if (core.maxRecords != null) assertTrue("limit raised: $what", out.maxRecords != null && out.maxRecords <= core.maxRecords)
            if (out.decision == AiDecision.DENY) assertTrue("a denial allows data: $what", out.allowed.isEmpty() || core.decision == AiDecision.DENY)
            checked++
        }
        assertTrue(checked > 100_000)
    }
}
