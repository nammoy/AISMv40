package com.app.aisheildme.namtran.tier2_vault.gateway

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConsentRuleEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CoreDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultTime
import javax.inject.Inject
import javax.inject.Singleton

/** A consent rule in force, with its category resolved. */
data class ActiveConsent(
    val category: DataCategory,
    val allowShare: Boolean,
    val minimumRequiredOnly: Boolean,
    val rule: ConsentRuleEntity,
)

/**
 * The single entry point Tier 3 (AI Negotiator) uses into the vault.
 *
 * Phase 0 covers what the policy engine needs: the consent rules in force and the audit log.
 * Consent-filtered record reads are added in Phase 1 together with the policy engine.
 */
interface VaultGateway {

    /**
     * Consent in force for [userId] in [domain] at [at] (a [VaultTime] timestamp): one entry per
     * category, from the most recent rule whose window contains [at]. Categories with no rule, or
     * with a code this app version does not know, are absent and must be treated as not consented.
     *
     * With an [agentCode], a rule for that agent wins over a domain-wide rule (gent_code null) for
     * the same category; rules for other agents never apply. Without one, only domain-wide rules count.
     */
    suspend fun activeConsent(
        userId: Long,
        domain: VaultDomain,
        at: String = VaultTime.now(),
        agentCode: String? = null,
    ): Map<DataCategory, ActiveConsent>

    /** Writes one AI decision to `ai_request_log`. Every Tier 3 decision goes through here. */
    suspend fun recordDecision(entry: AiRequestLogEntity): Long

    /** The audit trail for [userId], newest first. */
    suspend fun decisions(userId: Long): List<AiRequestLogEntity>
}

@Singleton
class RoomVaultGateway @Inject constructor(
    private val core: CoreDao,
) : VaultGateway {

    override suspend fun activeConsent(userId: Long, domain: VaultDomain, at: String, agentCode: String?): Map<DataCategory, ActiveConsent> =
        core.consentRules(userId, domain)
            .filter { it.effective_from <= at && (it.effective_to == null || it.effective_to > at) }
            .filter { it.agent_code == null || it.agent_code == agentCode }
            .mapNotNull { rule -> DataCategory.fromCode(rule.data_category)?.let { it to rule } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (category, rules) ->
                val forAgent = rules.filter { it.agent_code != null }
                val rule = (forAgent.ifEmpty { rules }).maxBy { it.effective_from }
                ActiveConsent(category, rule.allow_share, rule.minimum_required_only, rule)
            }

    override suspend fun recordDecision(entry: AiRequestLogEntity): Long = core.insertAiRequest(entry)

    override suspend fun decisions(userId: Long): List<AiRequestLogEntity> = core.aiRequests(userId)
}
