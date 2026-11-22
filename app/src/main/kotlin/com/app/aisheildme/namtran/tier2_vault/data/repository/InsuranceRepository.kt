package com.app.aisheildme.namtran.tier2_vault.data.repository

import com.app.aisheildme.namtran.core.common.AppException
import com.app.aisheildme.namtran.tier2_vault.data.local.SessionStore
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClaimStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClaimType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceClaimEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceCoverageCategoryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceCoverageRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePolicyCoverageEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePolicyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePolicySummary
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePolicyTypeEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePremiumEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceProviderEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceProviderType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NetworkType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.PolicyStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.PremiumPaymentStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import java.time.LocalDate
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

/** Form input for a new policy. Dates are ISO yyyy-MM-dd. */
data class NewInsurancePolicy(
    val policyTypeName: String = "HEALTH",
    val providerName: String = "",
    val providerType: InsuranceProviderType = InsuranceProviderType.CARRIER,
    val providerPhone: String = "",
    val planName: String = "",
    val planCode: String = "",
    val networkType: NetworkType? = null,
    val policyNumber: String = "",
    val groupNumber: String = "",
    val coverageStartDate: String = "",
    val coverageEndDate: String = "",
)

data class NewInsuranceClaim(
    val claimNumber: String,
    val claimType: ClaimType,
    val serviceDate: String,
    val billedAmount: Double?,
    val paidAmount: Double?,
    val status: ClaimStatus = ClaimStatus.SUBMITTED,
)

data class NewInsurancePremium(
    val periodStart: String,
    val periodEnd: String,
    val amount: Double,
    val dueDate: String,
)

data class NewInsuranceCoverage(
    val categoryId: Long,
    val name: String,
    val limit: Double?,
    val deductible: Double?,
    val copay: Double?,
)

/**
 * Insurance is local-first: the 3NF insurance_* tables are the source of truth (there is no
 * insurance endpoint on the server). The only server input is the profile's InsuranceInfo,
 * used to pre-fill the first policy form.
 */
@Singleton
class InsuranceRepository @Inject constructor(
    private val dao: InsuranceDao,
    private val vaultUsers: VaultUserRepository,
    private val sessionStore: SessionStore,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observePolicies(): Flow<List<InsurancePolicySummary>> =
        sessionStore.user.flatMapLatest { user ->
            if (user == null || user.id == 0) flowOf(emptyList())
            else dao.observePolicies(vaultUsers.ensureUser(user))
        }

    fun observePolicy(policyId: Long): Flow<InsurancePolicySummary?> = dao.observePolicySummary(policyId)
    fun observeCoverage(policyId: Long): Flow<List<InsuranceCoverageRow>> = dao.observeCoverage(policyId)
    fun observePremiums(policyId: Long): Flow<List<InsurancePremiumEntity>> = dao.observePremiums(policyId)
    fun observeClaims(policyId: Long): Flow<List<InsuranceClaimEntity>> = dao.observeClaims(policyId)

    suspend fun policyTypes(): List<InsurancePolicyTypeEntity> = dao.policyTypes()
    suspend fun coverageCategories(): List<InsuranceCoverageCategoryEntity> = dao.coverageCategories()

    /** Pre-fill from the server profile (provider / policy # / group #) when present. */
    suspend fun profilePrefill(): NewInsurancePolicy {
        val info = sessionStore.currentUser()?.insurance ?: return NewInsurancePolicy()
        return NewInsurancePolicy(
            providerName = info.provider.orEmpty(),
            policyNumber = info.policyNumber.orEmpty(),
            groupNumber = info.groupNumber.orEmpty(),
        )
    }

    suspend fun createPolicy(input: NewInsurancePolicy): Long {
        val userId = vaultUsers.currentUserId() ?: throw AppException("Please sign in again.")
        validate(input)
        val typeId = dao.policyTypeId(input.policyTypeName)
            ?: throw AppException("Unknown policy type.")
        val start = input.coverageStartDate.trim()
        val end = input.coverageEndDate.trim().ifEmpty { null }
        return dao.createPolicy(
            userId = userId,
            provider = InsuranceProviderEntity(
                provider_name = input.providerName.trim(),
                provider_type = input.providerType,
                phone = input.providerPhone.trim().ifEmpty { null },
            ),
            planName = input.planName.trim(),
            planCode = input.planCode.trim().ifEmpty { null },
            policyTypeId = typeId,
            networkType = input.networkType,
        ) { planId ->
            InsurancePolicyEntity(
                user_id = userId,
                insurance_plan_id = planId,
                policy_number = input.policyNumber.trim(),
                group_number = input.groupNumber.trim().ifEmpty { null },
                policy_status = statusFor(start, end),
                coverage_start_date = start,
                coverage_end_date = end,
                primary_insured_user_id = userId,
            )
        }
    }

    suspend fun deletePolicy(policyId: Long) = dao.deletePolicy(policyId)

    suspend fun addClaim(policyId: Long, claim: NewInsuranceClaim): Long {
        if (claim.claimNumber.isBlank()) throw AppException("Claim number is required.")
        requireDate(claim.serviceDate, "Service date", optional = true)
        return dao.insertClaim(
            InsuranceClaimEntity(
                insurance_policy_id = policyId,
                claim_number = claim.claimNumber.trim(),
                claim_type = claim.claimType,
                service_date = claim.serviceDate.trim().ifEmpty { null },
                claim_status = claim.status,
                billed_amount = claim.billedAmount ?: 0.0,
                paid_amount = claim.paidAmount ?: 0.0,
            ),
        )
    }

    suspend fun deleteClaim(claimId: Long) = dao.deleteClaim(claimId)

    suspend fun addPremium(policyId: Long, premium: NewInsurancePremium): Long {
        requireDate(premium.periodStart, "Period start")
        requireDate(premium.periodEnd, "Period end")
        requireDate(premium.dueDate, "Due date", optional = true)
        if (premium.periodEnd < premium.periodStart) throw AppException("Period end is before period start.")
        if (premium.amount < 0) throw AppException("Premium amount can't be negative.")
        return dao.insertPremium(
            InsurancePremiumEntity(
                insurance_policy_id = policyId,
                billing_period_start = premium.periodStart.trim(),
                billing_period_end = premium.periodEnd.trim(),
                premium_amount = premium.amount,
                payment_due_date = premium.dueDate.trim().ifEmpty { null },
            ),
        )
    }

    suspend fun setPremiumPaid(premium: InsurancePremiumEntity, paid: Boolean) =
        dao.updatePremium(
            premium.copy(payment_status = if (paid) PremiumPaymentStatus.PAID else PremiumPaymentStatus.DUE),
        )

    suspend fun deletePremium(premiumId: Long) = dao.deletePremium(premiumId)

    suspend fun addCoverage(policyId: Long, coverage: NewInsuranceCoverage): Long {
        if (coverage.name.isBlank()) throw AppException("Coverage name is required.")
        return dao.insertCoverage(
            InsurancePolicyCoverageEntity(
                insurance_policy_id = policyId,
                insurance_coverage_category_id = coverage.categoryId,
                coverage_name = coverage.name.trim(),
                coverage_limit_amount = coverage.limit,
                deductible_amount = coverage.deductible,
                copay_amount = coverage.copay,
            ),
        )
    }

    suspend fun deleteCoverage(coverageId: Long) = dao.deleteCoverage(coverageId)

    // ------------------------------------------------------------------ validation

    private fun validate(input: NewInsurancePolicy) {
        if (input.providerName.isBlank()) throw AppException("Insurance company is required.")
        if (input.planName.isBlank()) throw AppException("Plan name is required.")
        if (input.policyNumber.isBlank()) throw AppException("Policy number is required.")
        requireDate(input.coverageStartDate, "Coverage start date")
        requireDate(input.coverageEndDate, "Coverage end date", optional = true)
        val end = input.coverageEndDate.trim()
        if (end.isNotEmpty() && end < input.coverageStartDate.trim()) {
            throw AppException("Coverage end date is before the start date.")
        }
    }

    companion object {
        fun requireDate(value: String, label: String, optional: Boolean = false) {
            val v = value.trim()
            if (v.isEmpty()) {
                if (optional) return
                throw AppException("$label is required.")
            }
            try {
                LocalDate.parse(v)
            } catch (e: DateTimeParseException) {
                throw AppException("$label must be in YYYY-MM-DD format.")
            }
        }

        fun statusFor(start: String, end: String?, today: LocalDate = LocalDate.now()): PolicyStatus {
            val s = LocalDate.parse(start)
            val e = end?.let(LocalDate::parse)
            return when {
                s.isAfter(today) -> PolicyStatus.PENDING
                e != null && e.isBefore(today) -> PolicyStatus.EXPIRED
                else -> PolicyStatus.ACTIVE
            }
        }
    }
}
