package com.app.aisheildme.namtran.tier4_vendor

import kotlinx.coroutines.flow.Flow

/**
 * Tier 3 → Tier 4 contract. Tier 4 executes vendor requests that Tier 3 has already approved;
 * it never reasons or decides. Phase 0 defines the contract; Phase 3 implements it.
 */
interface VendorGateway {
    /** What the vendor behind `vendor_connection.connection_id` [connectionId] can do. */
    suspend fun capabilities(connectionId: Long): Set<VendorCapability>

    /** Queues an outbound request. Rejects anything not in [VendorRequestStatus.APPROVED]. */
    suspend fun enqueue(request: VendorRequest): String

    fun observe(requestId: String): Flow<VendorRequestStatus>
}

enum class VendorCapability {
    FETCH_RECORDS,
    REQUEST_APPOINTMENT,
    CHECK_ELIGIBILITY,
    SUBMIT_CLAIM,
    CLAIM_STATUS,
    DISPUTE_TRANSACTION,
    ORDER_STATUS,
    REQUEST_RETURN,
}

enum class VendorRequestStatus { DRAFT, APPROVED, SENT, ACKNOWLEDGED, COMPLETED, FAILED }

data class VendorRequest(
    val connectionId: Long,
    val capability: VendorCapability,
    /** Already minimized/masked by the Tier 3 policy engine. */
    val payload: Map<String, String>,
    /** `ai_request_log.ai_request_id` of the decision that allowed this request. */
    val decisionId: Long,
    val status: VendorRequestStatus = VendorRequestStatus.DRAFT,
)
