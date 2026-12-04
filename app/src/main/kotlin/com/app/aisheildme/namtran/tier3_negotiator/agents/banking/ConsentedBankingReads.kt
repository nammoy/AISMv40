package com.app.aisheildme.namtran.tier3_negotiator.agents.banking

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionRow
import com.app.aisheildme.namtran.tier2_vault.gateway.BankingVault
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.NotPermittedException
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision

/**
 * The only way the Banking agent reads the vault (step 2.1). Every read checks the policy decision
 * first: a category outside `decision.allowed` is never read (it throws), and the account name on
 * transactions is blanked unless [DataCategory.FINANCE_ACCOUNT_SUMMARY] is allowed. Account numbers
 * ([DataCategory.FINANCE_ACCOUNT_NUMBERS]) are never read at all.
 */
class ConsentedBankingReads(
    private val vault: BankingVault,
    private val decision: PolicyDecision?,
    private val userId: Long,
) {
    fun allows(category: DataCategory): Boolean {
        val d = decision ?: return false
        return d.permitsUse && category in d.allowed
    }

    private fun require(category: DataCategory) {
        if (!allows(category)) throw NotPermittedException(category)
    }

    suspend fun accounts(): List<BankAccountRow> {
        require(DataCategory.FINANCE_ACCOUNT_SUMMARY)
        return vault.accounts(userId)
    }

    /** Transactions dated on [fromDate, toDate) ("yyyy-MM-dd"), newest first. */
    suspend fun transactions(fromDate: String, toDate: String): List<BankTransactionRow> {
        require(DataCategory.FINANCE_TRANSACTIONS)
        val rows = vault.transactions(userId, fromDate, toDate)
        return if (allows(DataCategory.FINANCE_ACCOUNT_SUMMARY)) rows else rows.map { it.copy(account_name = null) }
    }
}
