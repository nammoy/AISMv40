package com.app.aisheildme.namtran.tier3_negotiator.policy

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConsentStatus
import com.app.aisheildme.namtran.tier2_vault.gateway.ActiveConsent
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier2_vault.gateway.Sensitivity
import javax.inject.Inject

/**
 * Decides whether Tier 3 may use or share data. Plain Kotlin with no model involved: the same
 * request and consent always give the same decision, and nothing a model or a vendor writes can
 * change it.
 *
 * Rules, in order:
 *  1. A category that does not belong to the request's domain is withheld.
 *  2. [Purpose.LOCAL_ANSWER]: reading on the device shares nothing, so every remaining category is
 *     allowed (APPROVE).
 *  3. [Purpose.SHARE_WITH_VENDOR]:
 *     - while [outboundEnabled] is false (all of Phase 1) the whole request is denied;
 *     - the connection to the destination must be ACTIVE, otherwise DENY;
 *     - a category with no consent rule in force, or with `allow_share = 0`, is withheld;
 *     - nothing left to share: DENY; a RESTRICTED category left: ASK_USER (the user approves it
 *       explicitly); something withheld or `minimum_required_only = 1`: MINIMIZE; otherwise APPROVE.
 *
 * The engine only decides. [PolicyGate] reads the consent and writes every decision to the audit log.
 */
class PolicyEngine(private val outboundEnabled: Boolean) {

    /** Phase 1 binding: nothing may leave the device. */
    @Inject constructor() : this(outboundEnabled = false)

    fun decide(request: PolicyRequest, consent: Map<DataCategory, ActiveConsent>): PolicyDecision {
        val domain = request.domain
        val (inDomain, outOfDomain) = request.categories.partition { domain != null && domain in it.domains }
        val notes = mutableListOf<String>()
        if (outOfDomain.isNotEmpty()) notes += "not part of $domain: ${codes(outOfDomain)}"

        return when (request.purpose) {
            Purpose.LOCAL_ANSWER -> local(inDomain.toSet(), outOfDomain.toSet(), notes)
            Purpose.SHARE_WITH_VENDOR -> share(request, inDomain.toSet(), outOfDomain.toSet(), consent, notes)
        }
    }

    private fun local(allowed: Set<DataCategory>, withheld: Set<DataCategory>, notes: List<String>): PolicyDecision {
        val base = if (allowed.isEmpty() && withheld.isEmpty()) {
            "Answered on the device; no vault data used."
        } else {
            "Read on the device; nothing is shared."
        }
        return when {
            allowed.isEmpty() && withheld.isNotEmpty() -> decision(AiDecision.DENY, "Nothing usable requested", allowed, withheld, notes)
            withheld.isNotEmpty() -> decision(AiDecision.MINIMIZE, base, allowed, withheld, notes)
            else -> decision(AiDecision.APPROVE, base, allowed, withheld, notes)
        }
    }

    private fun share(
        request: PolicyRequest,
        inDomain: Set<DataCategory>,
        outOfDomain: Set<DataCategory>,
        consent: Map<DataCategory, ActiveConsent>,
        notes: MutableList<String>,
    ): PolicyDecision {
        val all = inDomain + outOfDomain
        if (!outboundEnabled) {
            return decision(AiDecision.DENY, "Sharing is turned off: data never leaves the device in this version", emptySet(), all, notes)
        }
        val status = request.destination!!.connectionStatus
        if (status != ConsentStatus.ACTIVE) {
            return decision(AiDecision.DENY, "The connection to this organization is $status, not ACTIVE", emptySet(), all, notes)
        }

        val allowed = mutableSetOf<DataCategory>()
        val withheld = outOfDomain.toMutableSet()
        var minimumOnly = false
        for (category in inDomain) {
            val rule = consent[category]
            when {
                rule == null -> {
                    withheld += category
                    notes += "no consent for ${category.code}"
                }
                !rule.allowShare -> {
                    withheld += category
                    notes += "sharing not allowed for ${category.code}"
                }
                else -> {
                    allowed += category
                    if (rule.minimumRequiredOnly) minimumOnly = true
                }
            }
        }

        val restricted = allowed.filter { it.sensitivity == Sensitivity.RESTRICTED }
        return when {
            allowed.isEmpty() -> decision(AiDecision.DENY, "No consent to share any of the requested data", allowed, withheld, notes)
            restricted.isNotEmpty() ->
                decision(AiDecision.ASK_USER, "Restricted data needs the user's explicit approval: ${codes(restricted)}", allowed, withheld, notes)
            withheld.isNotEmpty() || minimumOnly ->
                decision(AiDecision.MINIMIZE, "Share only the minimum required", allowed, withheld, notes)
            else -> decision(AiDecision.APPROVE, "Consent allows sharing", allowed, withheld, notes)
        }
    }

    private fun decision(
        decision: AiDecision,
        base: String,
        allowed: Set<DataCategory>,
        withheld: Set<DataCategory>,
        notes: List<String>,
    ) = PolicyDecision(
        decision = decision,
        reason = if (notes.isEmpty()) base else "$base (${notes.joinToString("; ")})",
        allowed = allowed,
        withheld = withheld,
    )

    private fun codes(categories: Collection<DataCategory>) = categories.joinToString(",") { it.code }
}
