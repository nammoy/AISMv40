package com.app.aisheildme.namtran.tier3_negotiator.policy

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConsentStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory

/** Why Tier 3 wants the data. Recorded with every decision. */
enum class Purpose {
    /** Answer the user on the device. Nothing is sent anywhere. */
    LOCAL_ANSWER,

    /** Send data to a vendor through Tier 4. Not allowed in Phase 1. */
    SHARE_WITH_VENDOR,
}

/** Where shared data would go: the `organization` row and the state of the user's connection to it. */
data class Destination(
    val organizationId: Long,
    val connectionStatus: ConsentStatus,
)

/**
 * One question to the policy engine: may [categories] of [userId]'s data in [domain] be used for
 * [purpose]? [domain] is null for a general request that reads no vault data (then [categories]
 * must be empty). [destination] is required for [Purpose.SHARE_WITH_VENDOR] and must be null for
 * [Purpose.LOCAL_ANSWER].
 */
data class PolicyRequest(
    val userId: Long,
    val domain: VaultDomain?,
    val categories: Set<DataCategory>,
    val purpose: Purpose,
    val destination: Destination? = null,
    /** The negotiator task asking, written into the audit reason. */
    val taskId: String? = null,
    /** The agent asking; consent given to that agent only (consent_rule.agent_code) then applies. */
    val agentCode: String? = null,
    /** `<agent>.<intent>`, for policy rules scoped to an intent. */
    val intentCode: String? = null,
    /** The tools that will read the data, for policy rules scoped to a tool. */
    val toolCodes: Set<String> = emptySet(),
) {
    init {
        require(domain != null || categories.isEmpty()) { "A request without a domain cannot name data categories" }
        when (purpose) {
            Purpose.LOCAL_ANSWER -> require(destination == null) { "A local answer has no destination" }
            Purpose.SHARE_WITH_VENDOR -> require(destination != null) { "Sharing needs a destination" }
        }
    }
}

/**
 * The engine's answer. [allowed] may be used (for [AiDecision.MINIMIZE], only the minimum needed);
 * [withheld] must not be used or sent. [reason] is plain language and goes into `ai_request_log`.
 * [maxRecords], when set by a LIMIT policy rule, caps how many records one tool may return.
 */
data class PolicyDecision(
    val decision: AiDecision,
    val reason: String,
    val allowed: Set<DataCategory>,
    val withheld: Set<DataCategory>,
    val maxRecords: Int? = null,
) {
    val permitsUse: Boolean get() = decision != AiDecision.DENY
}
