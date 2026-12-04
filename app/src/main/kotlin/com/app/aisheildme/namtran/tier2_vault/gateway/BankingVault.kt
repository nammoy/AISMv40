package com.app.aisheildme.namtran.tier2_vault.gateway

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CommerceDao
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Read-only banking data for Tier 3 (step 2.1), beside [HealthVault]. Each read belongs to one data
 * category (named on the method); Tier 3 only calls a read after the policy gate allowed it (see
 * `ConsentedBankingReads`). Account numbers are never read. Amounts are signed: money out is negative.
 */
interface BankingVault {
    /** [DataCategory.FINANCE_ACCOUNT_SUMMARY]: accounts with bank and balance, closed ones included. */
    suspend fun accounts(userId: Long): List<BankAccountRow>

    /** [DataCategory.FINANCE_TRANSACTIONS]: transactions dated on [fromDate, toDate) ("yyyy-MM-dd"), newest first. */
    suspend fun transactions(userId: Long, fromDate: String, toDate: String): List<BankTransactionRow>
}

@Singleton
class RoomBankingVault @Inject constructor(
    private val dao: CommerceDao,
) : BankingVault {
    override suspend fun accounts(userId: Long) = dao.bankAccounts(userId)
    override suspend fun transactions(userId: Long, fromDate: String, toDate: String) = dao.bankTransactions(userId, fromDate, toDate)
}
