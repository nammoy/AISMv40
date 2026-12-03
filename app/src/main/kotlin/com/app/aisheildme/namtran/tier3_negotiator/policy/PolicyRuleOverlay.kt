package com.app.aisheildme.namtran.tier3_negotiator.policy

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalogProvider
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogPolicyRule
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyScopeType
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import javax.inject.Inject

/**
 * The `policy_rules` rows from the agent catalog, applied after [PolicyEngine] (step 2.0f). A rule
 * can only make a decision stricter, never looser:
 *  - the decision only moves up `APPROVE < MINIMIZE < ASK_USER < DENY`;
 *  - categories only move from allowed to withheld;
 *  - the record limit only goes down.
 * This is enforced here in code, whatever the rows say; a property test checks it for every rule
 * against every possible core decision.
 *
 * A rule applies when its scope matches the request: AGENT (`agentCode`), INTENT (`intentCode`),
 * TOOL (one of `toolCodes`), DOMAIN (the vault domain) or CATEGORY (one of the requested
 * categories). Effects: DENY; ASK_USER and MINIMIZE (raise the decision; they matter when data is
 * shared, through the approval sheet); WITHHOLD_CATEGORY (`{"category": code}`); LIMIT
 * (`{"max_records": n}`). A WITHHOLD_CATEGORY or LIMIT rule with a broken parameter denies.
 */
class PolicyRuleOverlay(private val rules: suspend () -> List<CatalogPolicyRule>) {

    @Inject constructor(catalogs: AgentCatalogProvider) : this({ catalogs.get().catalog.policyRules })

    suspend fun apply(request: PolicyRequest, core: PolicyDecision): PolicyDecision = tighten(request, core, rules())

    companion object {
        val NONE = PolicyRuleOverlay { emptyList() }

        /** The strictness order of decisions. MASK is a form of minimizing. */
        fun rank(decision: AiDecision): Int = when (decision) {
            AiDecision.APPROVE -> 0
            AiDecision.MINIMIZE, AiDecision.MASK -> 1
            AiDecision.ASK_USER -> 2
            AiDecision.DENY -> 3
        }

        fun matches(rule: CatalogPolicyRule, request: PolicyRequest): Boolean {
            val v = rule.scopeValue
            return when (rule.scopeType) {
                PolicyScopeType.AGENT -> request.agentCode == v
                PolicyScopeType.INTENT -> request.intentCode == v
                PolicyScopeType.TOOL -> v in request.toolCodes
                PolicyScopeType.DOMAIN -> request.domain?.name == v
                PolicyScopeType.CATEGORY -> request.categories.any { it.code == v }
            }
        }

        /** [core] with every enabled matching rule of [rules] applied, in the order given. */
        fun tighten(request: PolicyRequest, core: PolicyDecision, rules: List<CatalogPolicyRule>): PolicyDecision {
            val applied = rules.filter { it.enabled && matches(it, request) }
            if (applied.isEmpty()) return core
            var d = core
            for (rule in applied) d = effect(rule, d)
            val notes = applied.joinToString("; ") { "${it.code}: ${it.reason}" }
            return d.copy(reason = "${d.reason} [policy rules: $notes]")
        }

        private fun effect(rule: CatalogPolicyRule, d: PolicyDecision): PolicyDecision = when (rule.effect) {
            PolicyEffect.DENY -> deny(d)
            PolicyEffect.ASK_USER -> d.atLeast(AiDecision.ASK_USER)
            PolicyEffect.MINIMIZE -> d.atLeast(AiDecision.MINIMIZE)
            PolicyEffect.WITHHOLD_CATEGORY -> {
                val category = rule.param(CATEGORY)?.let(DataCategory::fromCode)
                when {
                    category == null -> deny(d)
                    category !in d.allowed -> d
                    else -> {
                        val allowed = d.allowed - category
                        d.copy(allowed = allowed, withheld = d.withheld + category)
                            .atLeast(if (allowed.isEmpty()) AiDecision.DENY else AiDecision.MINIMIZE)
                    }
                }
            }
            PolicyEffect.LIMIT -> {
                val max = (rule.params[MAX_RECORDS] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
                if (max == null) deny(d) else d.copy(maxRecords = minOf(d.maxRecords ?: max, max))
            }
        }

        private fun deny(d: PolicyDecision) = d.copy(decision = AiDecision.DENY, allowed = emptySet(), withheld = d.withheld + d.allowed)

        private fun PolicyDecision.atLeast(target: AiDecision) = if (rank(decision) >= rank(target)) this else copy(decision = target)

        private fun CatalogPolicyRule.param(key: String): String? = (params[key] as? JsonPrimitive)?.contentOrNull

        const val CATEGORY = "category"
        const val MAX_RECORDS = "max_records"
    }
}
