package com.app.aisheildme.namtran.tier3_negotiator.policy

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestDomain
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.VaultGateway
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The only way Tier 3 gets a policy decision. It reads the consent in force, asks the
 * [PolicyEngine], lets the catalog's policy rules make that stricter ([PolicyRuleOverlay]), and writes the decision to `ai_request_log` before returning it, so there is no
 * decision without an audit row.
 */
@Singleton
class PolicyGate @Inject constructor(
    private val vault: VaultGateway,
    private val engine: PolicyEngine,
    private val overlay: PolicyRuleOverlay = PolicyRuleOverlay.NONE,
) {

    suspend fun check(request: PolicyRequest): PolicyDecision = checkAudited(request).decision

    /** Like [check], also returning the i_request_log row written, so later records can point at it. */
    suspend fun checkAudited(request: PolicyRequest): AuditedDecision {
        val consent = request.domain
            ?.takeIf { request.purpose == Purpose.SHARE_WITH_VENDOR }
            ?.let { vault.activeConsent(request.userId, it, agentCode = request.agentCode) }
            .orEmpty()
        val decision = overlay.apply(request, engine.decide(request, consent))
        val auditId = vault.recordDecision(auditEntry(request, decision))
        return AuditedDecision(decision, auditId)
    }

    data class AuditedDecision(val decision: PolicyDecision, val auditId: Long)

    private fun auditEntry(request: PolicyRequest, decision: PolicyDecision) = AiRequestLogEntity(
        user_id = request.userId,
        organization_id = request.destination?.organizationId,
        request_domain = request.domain.toAiRequestDomain(),
        requested_data = request.categories.map { it.code }.sorted().joinToString(",").ifEmpty { NO_DATA },
        ai_decision = decision.decision,
        decision_reason = buildString {
            request.taskId?.let { append("task=").append(it).append(' ') }
            append(request.purpose.name).append(": ").append(decision.reason)
        },
    )

    companion object {
        /** `requested_data` value when a request reads no vault data. */
        const val NO_DATA = "none"
    }
}

/** Audit domain for a vault domain; a request with no domain is GENERAL. */
fun VaultDomain?.toAiRequestDomain(): AiRequestDomain =
    this?.let { AiRequestDomain.valueOf(it.name) } ?: AiRequestDomain.GENERAL
