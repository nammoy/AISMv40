package com.app.aisheildme.namtran.tier2_vault.bankimport

import androidx.room.withTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankingTransactionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Saves the accounts of a [BankImportDraft] the user kept into the vault, in one transaction (all
 * or nothing). Safe to repeat and to overlap: an account is found again by bank + "****1234", and a
 * transaction by the bank's ID for it (banking_transaction.external_transaction_id), so a file that
 * was imported before, or that covers some of the same days, adds only what is new.
 *
 * The vault's balance is the sum of an account's transactions, but a download covers only the last
 * weeks or months. So each account keeps one adjustment row ([BALANCE_ADJUSTMENT], a TRANSFER dated
 * the day before its first transaction) that makes the sum equal the bank's own balance from the
 * newest file. Being a transfer, it never counts as spending.
 */
@Singleton
class BankFileImporter @Inject constructor(
    private val db: AppDatabase,
) {
    data class Result(
        val accountsAdded: Int = 0,
        val accountsUpdated: Int = 0,
        val transactions: Int = 0,
        /** Transactions that were already in the vault and were not added again. */
        val alreadyInVault: Int = 0,
        /** Accounts whose balance now matches the bank's figure in the file. */
        val balancesMatched: Int = 0,
    ) {
        override fun toString(): String {
            val accounts = listOfNotNull(
                accountsAdded.takeIf { it > 0 }?.let { "${plural(it, "new account")}" },
                accountsUpdated.takeIf { it > 0 }?.let { "${plural(it, "account")} updated" },
            ).joinToString(" and ")
            return "${plural(transactions, "transaction")} added" + if (accounts.isNotEmpty()) " ($accounts)" else ""
        }

        private fun plural(n: Int, noun: String) = if (n == 1) "1 $noun" else "$n ${noun}s"
    }

    /** Saves the accounts in [keep] under the bank named [institution]. */
    suspend fun import(userId: Long, draft: BankImportDraft, keep: Set<String>, institution: String): Result = db.withTransaction {
        val commerce = db.commerceDao()
        val bankName = institution.trim().ifEmpty { draft.institution ?: UNKNOWN_BANK }
        val bankId = db.coreDao().organizationId(bankName, OrganizationType.BANK)
        var result = Result()

        for (account in draft.accounts) {
            if (account.key !in keep) continue
            val existing = commerce.bankAccountId(userId, bankId, account.maskedNumber)
            val accountId = existing ?: commerce.insertBankAccount(
                BankAccountEntity(
                    user_id = userId, organization_id = bankId, account_type = account.type,
                    account_name = account.label, masked_account_number = account.maskedNumber,
                    currency_code = account.currency,
                ),
            )
            result = if (existing == null) result.copy(accountsAdded = result.accountsAdded + 1) else result.copy(accountsUpdated = result.accountsUpdated + 1)

            val lastBefore = commerce.lastTransactionDate(accountId, BALANCE_ADJUSTMENT)
            val known = commerce.externalTransactionIds(accountId).toHashSet()
            var addedSum = 0.0
            for (t in account.transactions) {
                if (!known.add(t.externalId)) { result = result.copy(alreadyInVault = result.alreadyInVault + 1); continue }
                commerce.insertBankTransaction(
                    BankingTransactionEntity(
                        bank_account_id = accountId, transaction_date = t.date, transaction_type = t.type,
                        description = t.description, amount = t.amount, currency_code = account.currency,
                        merchant_name = t.merchant, external_transaction_id = t.externalId,
                    ),
                )
                addedSum += t.amount
                result = result.copy(transactions = result.transactions + 1)
            }

            val balance = account.balance
            val asOf = account.balanceAsOf ?: account.endDate ?: account.transactions.maxOfOrNull { it.date }
            val target: Pair<Double, String>? = when {
                // The file is at least as new as what the vault had: its balance is the truth.
                balance != null && asOf != null && (lastBefore == null || asOf >= lastBefore) -> {
                    result = result.copy(balancesMatched = result.balancesMatched + 1)
                    val others = commerce.transactionSumUpTo(accountId, asOf, BALANCE_ADJUSTMENT)
                    (balance - others) to asOf
                }
                // An older file: keep today's balance by taking what it added out of the adjustment.
                BALANCE_ADJUSTMENT in known && addedSum != 0.0 -> {
                    val all = commerce.transactionSumUpTo(accountId, FAR_FUTURE, "")
                    val others = commerce.transactionSumUpTo(accountId, FAR_FUTURE, BALANCE_ADJUSTMENT)
                    (all - others - addedSum) to FAR_FUTURE
                }
                else -> null
            }
            if (target != null) {
                commerce.deleteTransactionByExternalId(accountId, BALANCE_ADJUSTMENT)
                val amount = target.first
                if (abs(amount) >= 0.005) {
                    val first = commerce.firstTransactionDate(accountId, BALANCE_ADJUSTMENT) ?: target.second
                    commerce.insertBankTransaction(
                        BankingTransactionEntity(
                            bank_account_id = accountId,
                            transaction_date = LocalDate.parse(first).minusDays(1).toString(),
                            transaction_type = BankTransactionType.TRANSFER,
                            description = ADJUSTMENT_DESCRIPTION, amount = Math.round(amount * 100) / 100.0,
                            currency_code = account.currency, external_transaction_id = BALANCE_ADJUSTMENT,
                        ),
                    )
                }
            }
        }
        result
    }

    companion object {
        /** external_transaction_id of the one row per account that carries the balance from before the imported history. */
        const val BALANCE_ADJUSTMENT = "aism:balance-before-import"
        const val ADJUSTMENT_DESCRIPTION = "Balance before the imported transactions"
        private const val UNKNOWN_BANK = "My bank"
        private const val FAR_FUTURE = "9999-12-31"
    }
}
