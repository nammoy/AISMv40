package com.app.aisheildme.namtran.tier2_vault.data.local.db

import app.cash.turbine.test
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankingTransactionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClaimType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceClaimEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceClaimLineEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceDocumentEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceDocumentType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePolicyCoverageEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePolicyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePremiumEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceProviderEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceProviderType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MemberRelationship
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NetworkType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.PolicyStatus
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Insurance module: seeds, policy creation transaction, joins, cascades, cross-module FKs, triggers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InsuranceVaultTest {

    private lateinit var db: AppDatabase
    private val dao get() = db.insuranceDao()
    private var userId = 0L

    @Before fun setUp() = runTest {
        db = newVaultDb()
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "L"))
    }

    @After fun tearDown() = db.close()

    private suspend fun newPolicy(
        number: String = "P-1",
        provider: String = "Blue Cross",
        plan: String = "Gold PPO",
        type: String = "HEALTH",
        start: String = "2026-01-01",
        status: PolicyStatus = PolicyStatus.ACTIVE,
    ): Long = dao.createPolicy(
        userId = userId,
        provider = InsuranceProviderEntity(provider_name = provider, provider_type = InsuranceProviderType.CARRIER, phone = "800"),
        planName = plan,
        planCode = null,
        policyTypeId = dao.policyTypeId(type)!!,
        networkType = NetworkType.PPO,
    ) { planId ->
        InsurancePolicyEntity(user_id = userId, insurance_plan_id = planId, policy_number = number, policy_status = status, coverage_start_date = start)
    }

    @Test
    fun referenceDataIsSeeded() = runTest {
        assertEquals(11, dao.policyTypes().size)
        assertEquals(14, dao.coverageCategories().size)
        assertEquals("HEALTH", dao.policyTypes().first().policy_type_name)
    }

    @Test
    fun createPolicyReusesProviderAndPlanAndAddsSelfMember() = runTest {
        val p1 = newPolicy(number = "P-1")
        newPolicy(number = "P-2") // same provider + plan
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM insurance_provider"))
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM insurance_plan"))
        assertEquals(2L, db.sql.scalar("SELECT COUNT(*) FROM insurance_policy"))
        dao.observeMembers(p1).test {
            val members = awaitItem()
            assertEquals(1, members.size)
            assertEquals(MemberRelationship.SELF, members.single().relationship_to_primary)
            assertEquals(userId, members.single().user_id)
        }
    }

    @Test
    fun duplicatePolicyNumberIsRejectedAndRolledBack() = runTest {
        newPolicy(number = "P-1")
        assertConstraintFails("UNIQUE") { newPolicy(number = "P-1") }
        // @Transaction rolled back: no orphan member row from the failed attempt.
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM insurance_member"))
    }

    @Test
    fun policySummaryJoinsPlanProviderTypeAndCountsClaims() = runTest {
        val expired = newPolicy(number = "OLD", provider = "Geico", plan = "Auto Basic", type = "AUTO", start = "2020-01-01", status = PolicyStatus.EXPIRED)
        val active = newPolicy(number = "NEW", start = "2026-01-01")
        dao.insertClaim(InsuranceClaimEntity(insurance_policy_id = active, claim_number = "C1", claim_type = ClaimType.MEDICAL, service_date = "2026-02-01"))
        dao.insertClaim(InsuranceClaimEntity(insurance_policy_id = active, claim_number = "C2", claim_type = ClaimType.MEDICAL, service_date = "2026-03-01"))

        dao.observePolicies(userId).test {
            val rows = awaitItem()
            // ACTIVE first, then by start date.
            assertEquals(listOf(active, expired), rows.map { it.insurance_policy_id })
            val first = rows.first()
            assertEquals("Blue Cross", first.provider_name)
            assertEquals("Gold PPO", first.plan_name)
            assertEquals("HEALTH", first.policy_type_name)
            assertEquals(NetworkType.PPO, first.network_type)
            assertEquals(2, first.claim_count)
            assertEquals("AUTO", rows[1].policy_type_name)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun deletingPolicyCascadesToEverythingUnderIt() = runTest {
        val policy = newPolicy()
        val category = dao.coverageCategories().first().insurance_coverage_category_id
        dao.insertCoverage(InsurancePolicyCoverageEntity(insurance_policy_id = policy, insurance_coverage_category_id = category, coverage_name = "Visits", copay_amount = 25.0))
        dao.insertPremium(InsurancePremiumEntity(insurance_policy_id = policy, billing_period_start = "2026-01-01", billing_period_end = "2026-01-31", premium_amount = 300.0))
        val claim = dao.insertClaim(InsuranceClaimEntity(insurance_policy_id = policy, claim_number = "C1", claim_type = ClaimType.MEDICAL))
        dao.insertClaimLine(InsuranceClaimLineEntity(insurance_claim_id = claim, line_number = 1, billed_amount = 100.0))
        dao.insertDocument(InsuranceDocumentEntity(insurance_policy_id = policy, document_type = InsuranceDocumentType.POLICY_CARD, document_title = "Card"))
        dao.insertDocument(InsuranceDocumentEntity(insurance_claim_id = claim, document_type = InsuranceDocumentType.EOB, document_title = "EOB"))

        dao.deletePolicy(policy)

        for (t in listOf("insurance_member", "insurance_policy_coverage", "insurance_premium", "insurance_claim", "insurance_claim_line", "insurance_document")) {
            assertEquals("$t should cascade", 0L, db.sql.scalar("SELECT COUNT(*) FROM $t"))
        }
        // Provider and plan are reusable reference rows.
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM insurance_plan"))
    }

    @Test
    fun deletingUserCascadesThroughPolicies() = runTest {
        val policy = newPolicy()
        dao.insertClaim(InsuranceClaimEntity(insurance_policy_id = policy, claim_number = "C1", claim_type = ClaimType.MEDICAL))
        db.coreDao().deleteUser(userId)
        assertEquals(0L, db.sql.scalar("SELECT COUNT(*) FROM insurance_policy"))
        assertEquals(0L, db.sql.scalar("SELECT COUNT(*) FROM insurance_claim"))
    }

    @Test
    fun documentMustBelongToPolicyOrClaim() = runTest {
        assertConstraintFails("insurance_document row rule") {
            dao.insertDocument(InsuranceDocumentEntity(document_type = InsuranceDocumentType.OTHER, document_title = "Orphan"))
        }
    }

    @Test
    fun premiumCanLinkToBankTransactionButNotToMissingOne() = runTest {
        val policy = newPolicy()
        val bank = db.coreDao().organizationId("Chase", OrganizationType.BANK)
        val acct = db.commerceDao().insertBankAccount(BankAccountEntity(user_id = userId, organization_id = bank, account_type = BankAccountType.CHECKING, masked_account_number = "****1"))
        val txn = db.commerceDao().insertBankTransaction(BankingTransactionEntity(bank_account_id = acct, transaction_date = "2026-01-03", transaction_type = BankTransactionType.PAYMENT, description = "Premium", amount = -300.0))
        dao.insertPremium(InsurancePremiumEntity(insurance_policy_id = policy, billing_period_start = "2026-01-01", billing_period_end = "2026-01-31", premium_amount = 300.0, bank_transaction_id = txn))
        assertConstraintFails("FOREIGN KEY") {
            dao.insertPremium(InsurancePremiumEntity(insurance_policy_id = policy, billing_period_start = "2026-02-01", billing_period_end = "2026-02-28", premium_amount = 300.0, bank_transaction_id = 9999))
        }
        assertConstraintFails("UNIQUE") {
            dao.insertPremium(InsurancePremiumEntity(insurance_policy_id = policy, billing_period_start = "2026-01-01", billing_period_end = "2026-01-31", premium_amount = 1.0))
        }
    }

    @Test
    fun insuranceCheckTriggers() = runTest {
        val policy = newPolicy()
        assertConstraintFails("insurance_claim.claim_type") {
            db.sql.execSQL("INSERT INTO insurance_claim(insurance_policy_id, claim_number, claim_type) VALUES ($policy, 'X', 'PET')")
        }
        assertConstraintFails("insurance_policy.policy_status") {
            db.sql.execSQL("UPDATE insurance_policy SET policy_status = 'PAUSED' WHERE insurance_policy_id = $policy")
        }
        assertConstraintFails("insurance_plan.metal_level") {
            db.sql.execSQL("UPDATE insurance_plan SET metal_level = 'DIAMOND'")
        }
    }
}
