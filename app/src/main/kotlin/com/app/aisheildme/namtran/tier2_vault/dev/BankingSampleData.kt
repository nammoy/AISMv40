package com.app.aisheildme.namtran.tier2_vault.dev

import androidx.room.withTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType.CREDIT
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType.DEBIT
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType.FEE
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType.INTEREST
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType.PAYMENT
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType.TRANSFER
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankingTransactionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Made-up bank accounts and transactions for development and testing (used from the debug-only
 * Agent Lab), beside [HealthSampleData]. Every name is fictional. Sample accounts have a masked
 * account number starting "SAMPLE-", so they can be removed again (their transactions go with them)
 * without touching real data.
 *
 * Dates are relative to [clock] and cover the last 120 days: a checking account (pay, rent, a power
 * bill that changes every month, a transfer, a card payment, an ATM fee), a savings account, a credit
 * card (three monthly subscriptions, weekly groceries and coffee, a dinner, an unclear card charge)
 * and a closed account.
 */
@Singleton
class BankingSampleData @Inject constructor(
    private val db: AppDatabase,
    private val clock: Clock,
) {
    data class Summary(val accounts: Int, val transactions: Int) {
        override fun toString() = "$accounts bank accounts, $transactions transactions"
    }

    suspend fun hasSampleData(userId: Long): Boolean = db.commerceDao().sampleBankAccountCount(userId) > 0

    /** Adds the sample accounts for [userId]. Does nothing if they are already there. */
    suspend fun add(userId: Long): Summary? {
        if (hasSampleData(userId)) return null
        val commerce = db.commerceDao()
        val today = LocalDate.now(clock)
        var count = 0

        db.withTransaction {
            val bank = db.coreDao().organizationId(BANK, OrganizationType.BANK)
            suspend fun account(tag: String, type: BankAccountType, name: String, closed: Boolean = false): Long =
                commerce.insertBankAccount(
                    BankAccountEntity(
                        user_id = userId, organization_id = bank, account_type = type, account_name = name,
                        masked_account_number = "SAMPLE-$userId-$tag",
                        opened_date = today.minusYears(if (closed) 6 else 3).toString(),
                        closed_date = if (closed) today.minusYears(1).toString() else null,
                    ),
                )

            suspend fun txn(account: Long, daysAgo: Long, type: BankTransactionType, amount: Double, description: String, merchant: String? = null) {
                count++
                commerce.insertBankTransaction(
                    BankingTransactionEntity(
                        bank_account_id = account, transaction_date = today.minusDays(daysAgo).toString(),
                        transaction_type = type, description = description, amount = amount, merchant_name = merchant,
                        external_transaction_id = "SAMPLE-$count",
                    ),
                )
            }

            val checking = account("CHK", BankAccountType.CHECKING, "Everyday Checking")
            val savings = account("SAV", BankAccountType.SAVINGS, "Rainy Day Savings")
            val card = account("CC", BankAccountType.CREDIT_CARD, "Cash Back Card")
            account("OLD", BankAccountType.CHECKING, "Old Checking", closed = true)

            txn(checking, 120, CREDIT, 3000.00, "Opening balance")
            txn(savings, 120, CREDIT, 8000.00, "Opening balance")
            listOf(106L, 76L, 46L, 16L).forEach { txn(checking, it, CREDIT, 2400.00, "Payroll deposit", "Acme Corp (sample)") }
            listOf(105L, 75L, 45L, 15L).forEach { txn(checking, it, DEBIT, -1500.00, "Rent", "Maple Court Apartments (sample)") }
            listOf(100L to -84.20, 70L to -97.35, 40L to -112.80, 10L to -121.44).forEach { (d, amount) ->
                txn(checking, d, DEBIT, amount, "Electric bill", "City Power & Light (sample)")
            }
            txn(checking, 14, TRANSFER, -500.00, "Transfer to Rainy Day Savings")
            txn(savings, 14, TRANSFER, 500.00, "Transfer from Everyday Checking")
            txn(checking, 12, PAYMENT, -600.00, "Payment to Cash Back Card")
            txn(card, 12, PAYMENT, 600.00, "Payment received, thank you")
            txn(checking, 3, FEE, -3.00, "ATM fee")
            txn(savings, 1, INTEREST, 6.85, "Interest paid")

            listOf(103L, 73L, 43L, 13L).forEach { txn(card, it, DEBIT, -15.49, "NETFLIX.COM", "Netflix") }
            listOf(98L, 68L, 38L, 8L).forEach { txn(card, it, DEBIT, -11.99, "Spotify USA", "Spotify") }
            listOf(95L, 65L, 35L, 5L).forEach { txn(card, it, DEBIT, -40.00, "Monthly membership", "FitLife Gym (sample)") }
            listOf(27L to -86.12, 20L to -64.37, 13L to -102.55, 6L to -71.80).forEach { (d, amount) ->
                txn(card, d, DEBIT, amount, "Groceries", "Green Basket Market (sample)")
            }
            listOf(16L, 9L, 2L).forEach { txn(card, it, DEBIT, -4.75, "Coffee", "Corner Coffee (sample)") }
            txn(card, 4, DEBIT, -58.40, "Dinner", "Luigi's Trattoria (sample)")
            txn(card, 1, DEBIT, -29.99, "SQ *BLUEWAVE 8885550134")
        }
        return Summary(accounts = 4, transactions = count)
    }

    /** Removes every sample account and its transactions for [userId]; real records are untouched. */
    suspend fun remove(userId: Long) = db.commerceDao().deleteSampleBankAccounts(userId)

    private companion object {
        const val BANK = "Harbor Community Bank (sample)"
    }
}
