package com.app.aisheildme.namtran.tier2_vault.bankimport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.TxnCategories
import androidx.room.withTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankingTransactionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ImportTargetRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.PayeeRuleEntity
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Saves the accounts of a [BankImportDraft] the user kept into the vault, in one transaction (all
 * or nothing). Safe to repeat and to overlap: an account is found again by bank + "****1234", and a
 * transaction by the bank's ID for it (banking_transaction.external_transaction_id), so a file that
 * was imported before, or that covers some of the same days, adds only what is new. Transactions
 * that look the same but carry a different ID are found before saving by [possibleDuplicates], and
 * the user decides.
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
        /** Possible duplicates the user left unticked, so not saved. */
        val skippedAsDuplicates: Int = 0,
        /** Transactions already in the vault that got details they lacked (posted date, category, type) or a corrected description. */
        val detailsAdded: Int = 0,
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

    /**
     * Transactions in [draft] that are new by their ID but look like ones already in the vault (see
     * [DuplicateMatcher]), for the review screen. An account is matched by its "****1234" at any
     * bank, since the bank's name can still be changed on that screen. Saves nothing.
     */
    suspend fun possibleDuplicates(userId: Long, draft: BankImportDraft): List<PossibleDuplicate> {
        val commerce = db.commerceDao()
        return draft.accounts.flatMap { account ->
            val accountIds = commerce.bankAccountIdsByNumber(userId, account.maskedNumber)
            if (accountIds.isEmpty()) return@flatMap emptyList()
            val known = accountIds.flatMapTo(HashSet()) { commerce.externalTransactionIds(it) + commerce.otherFileIds(it) }
            val fresh = account.transactions.filter { it.externalId !in known }
            val dates = fresh.mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull() }
            if (dates.isEmpty()) return@flatMap emptyList()
            val existing = commerce.transactionsBetween(
                accountIds,
                dates.min().minusDays(DuplicateMatcher.MAX_DAYS).toString(),
                dates.max().plusDays(DuplicateMatcher.MAX_DAYS).toString(),
                BALANCE_ADJUSTMENT,
            )
            val fileIds = account.transactions.mapTo(HashSet()) { it.externalId }
            DuplicateMatcher.match(fileIds, fresh, existing).map { (t, e) ->
                PossibleDuplicate(TransactionKey(account.key, t.externalId), t, e.transaction_date, e.description, e.amount, e.banking_transaction_id)
            }
        }.sortedWith(compareBy({ it.key.accountKey }, { it.incoming.date }))
    }

    /**
     * The user's say on a transaction: personal or business spending, or not spending at all (a
     * transfer, loan or card payment). With [samePayee], every other one from [payee] too, and the
     * choice is remembered so later imports from that payee follow it.
     */
    suspend fun classify(userId: Long, transactionId: Long, payee: String, samePayee: Boolean, choice: SpendingChoice): Int =
        db.withTransaction {
            val commerce = db.commerceDao()
            val counts = choice != SpendingChoice.NOT_SPENDING
            val ids = (listOf(transactionId) + if (samePayee) payeeTransactionIds(userId, payee) else emptyList()).distinct()
            var changed = 0
            ids.chunked(CHUNK).forEach { part ->
                changed += commerce.setTransactionSpending(userId, part, counts)
                choice.purpose?.let { commerce.setTransactionPurpose(userId, part, it) }
            }
            if (samePayee && changed > 0) {
                val old = commerce.payeeRules(userId).firstOrNull { BankTransactionRules.payeeOf(null, it.payee) == payee } ?: PayeeRuleEntity(userId, payee)
                if (old.payee != payee) commerce.deletePayeeRule(userId, old.payee) // saved before reference numbers were dropped
                commerce.savePayeeRule(old.copy(purpose = choice.purpose ?: old.purpose, counts_as_spending = counts))
            }
            changed
        }

    /** The user's transactions whose payee ([BankTransactionRules.payeeOf]) is [payee]. */
    suspend fun payeeTransactionIds(userId: Long, payee: String): List<Long> =
        db.commerceDao().payeeSources(userId).filter { it.payee == payee }.map { it.banking_transaction_id }

    /** How many of the user's transactions have this payee. */
    suspend fun payeeCount(userId: Long, payee: String): Int = payeeTransactionIds(userId, payee).size

    /** The user's open accounts a CSV file can be added to. */
    suspend fun importTargets(userId: Long): List<ImportTargetRow> = db.commerceDao().importTargets(userId)

    /**
     * Saves the accounts in [keep] under the bank named [institution], leaving out the transactions
     * in [skip] (possible duplicates the user didn't confirm). A skipped one that is in [sameAs] (its
     * vault copy's banking_transaction_id) is the same transaction: the vault copy takes the details
     * the file adds, and, when both IDs were made up from a CSV's contents, the file's ID, so the
     * next import of that file recognises it.
     */
    suspend fun import(
        userId: Long,
        draft: BankImportDraft,
        keep: Set<String>,
        institution: String,
        skip: Set<TransactionKey> = emptySet(),
        sameAs: Map<TransactionKey, Long> = emptyMap(),
        /** Accounts the user marked as business accounts, by key, with the business's name (blank = none given). */
        business: Map<String, String> = emptyMap(),
    ): Result = db.withTransaction {
        val commerce = db.commerceDao()
        val bankName = institution.trim().ifEmpty { draft.institution ?: UNKNOWN_BANK }
        val bankId = db.coreDao().organizationId(bankName, OrganizationType.BANK)
        var result = Result()
        // The user's own payee choices win over what the file says.
        val payeeRules = commerce.payeeRules(userId).associateBy { BankTransactionRules.payeeOf(null, it.payee) }
        fun ImportedBankTransaction.rule() = payeeRules[BankTransactionRules.payeeOf(merchant, description)]
        fun ImportedBankTransaction.chosenPurpose() = rule()?.purpose ?: purpose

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
            business[account.key]?.let { name -> commerce.setAccountUse(accountId, BankAccountUse.BUSINESS, name.trim().ifEmpty { null }) }
            result = if (existing == null) result.copy(accountsAdded = result.accountsAdded + 1) else result.copy(accountsUpdated = result.accountsUpdated + 1)

            val lastBefore = commerce.lastTransactionDate(accountId, BALANCE_ADJUSTMENT)
            val known = (commerce.externalTransactionIds(accountId) + commerce.otherFileIds(accountId)).toHashSet()
            var addedSum = 0.0
            for (t in account.transactions) {
                if (t.externalId in known) {
                    val filled = if (t.externalId == BALANCE_ADJUSTMENT) 0 else {
                        val details = commerce.fillTransactionDetails(accountId, t.externalId, t.date, t.postedDate, t.category, t.bankType, t.chosenPurpose())
                        val text = commerce.refreshMadeUpDescription(accountId, t.externalId, t.description, t.merchant, "$MADE_UP_CSV_ID%")
                        if (details + text > 0) 1 else 0
                    }
                    result = result.copy(alreadyInVault = result.alreadyInVault + 1, detailsAdded = result.detailsAdded + filled)
                    continue
                }
                val key = TransactionKey(account.key, t.externalId)
                if (key in skip) {
                    var filled = 0
                    sameAs[key]?.let { existingId ->
                        filled = commerce.fillTransactionDetailsById(existingId, accountId, t.date, t.postedDate, t.category, t.bankType, t.chosenPurpose())
                        if (t.externalId.startsWith(MADE_UP_CSV_ID) &&
                            commerce.adoptMadeUpId(existingId, accountId, t.externalId, "$MADE_UP_CSV_ID%") > 0
                        ) {
                            // Now carrying this row's ID (and remembering its old one), it also takes this row's description (the ID is made from it).
                            if (commerce.refreshMadeUpDescription(accountId, t.externalId, t.description, t.merchant, "$MADE_UP_CSV_ID%") > 0 && filled == 0) filled = 1
                        } else {
                            // Keeps its own ID; remembers this file's, so undoing either file keeps the row for the other.
                            commerce.setOtherFileId(existingId, accountId, t.externalId)
                        }
                        known += t.externalId
                    }
                    result = result.copy(skippedAsDuplicates = result.skippedAsDuplicates + 1, detailsAdded = result.detailsAdded + filled)
                    continue
                }
                known += t.externalId
                commerce.insertBankTransaction(
                    BankingTransactionEntity(
                        bank_account_id = accountId, transaction_date = t.date, transaction_type = t.type,
                        description = t.description, amount = t.amount, currency_code = account.currency,
                        merchant_name = t.merchant, external_transaction_id = t.externalId,
                        posted_date = t.postedDate, bank_category = t.category, bank_type = t.bankType,
                        purpose = t.chosenPurpose(), counts_as_spending = t.rule()?.counts_as_spending,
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

    /** What removing a file's transactions from one account would do, or did. */
    data class Removal(
        /** Transactions in the file. */
        val inFile: Int,
        /** Of those, the ones in the account that only this file has (what is removed). */
        val found: Int,
        /** Their sum (signed, as in the vault). */
        val amount: Double,
        /** True when the account's balance stays as it was (its adjustment row takes [amount]). */
        val balanceKept: Boolean,
        /** Ones in the account that another imported file also has: they stay, as that file's. */
        val shared: Int = 0,
    )

    /**
     * The account's "****1234" when [accountId] is one of [userId]'s accounts, else null: which
     * account of a multi-account OFX file is meant.
     */
    suspend fun maskedNumberOf(userId: Long, accountId: Long): String? = db.commerceDao().maskedNumberOf(userId, accountId)

    /**
     * Deletes one of [userId]'s accounts with all its transactions (they go with it, ON DELETE
     * CASCADE); an insurance premium that pointed at one of them keeps its record, unlinked. Returns
     * how many transactions went, or null when the account isn't the user's (nothing changes).
     */
    suspend fun deleteAccount(userId: Long, accountId: Long): Int? = db.withTransaction {
        val commerce = db.commerceDao()
        commerce.maskedNumberOf(userId, accountId) ?: return@withTransaction null
        val count = commerce.transactionCount(accountId)
        commerce.unlinkPremiums(accountId)
        if (commerce.deleteBankAccount(userId, accountId) == 0) null else count
    }

    /** What [removeFileTransactions] would remove; changes nothing. */
    suspend fun removalPreview(userId: Long, accountId: Long, fileIds: Collection<String>): Removal =
        removal(userId, accountId, fileIds)

    /**
     * Undoes a file import into the wrong account: deletes the account's transactions whose IDs are in
     * [fileIds] (the IDs the same file gives when read again: a bank's own, or the ones made from a
     * CSV row's contents). Only that account is touched, and never its balance-adjustment row. When the
     * account has one, it takes the removed sum, so the balance stays as it is (an import into an account
     * with one either kept the balance that way or set it from the file's own figure, which only a newer
     * file of the right account resets); without one, the balance drops by what is removed. All or nothing.
     */
    suspend fun removeFileTransactions(userId: Long, accountId: Long, fileIds: Collection<String>): Removal = db.withTransaction {
        val r = removal(userId, accountId, fileIds)
        val commerce = db.commerceDao()
        ids(fileIds).chunked(CHUNK).forEach {
            commerce.deleteUnsharedByExternalIds(accountId, it)
            commerce.handOverShared(accountId, it)
            commerce.forgetOtherFileIds(accountId, it)
        }
        if (r.found > 0 && r.balanceKept) commerce.shiftAdjustment(accountId, BALANCE_ADJUSTMENT, r.amount)
        r
    }

    private suspend fun removal(userId: Long, accountId: Long, fileIds: Collection<String>): Removal {
        val commerce = db.commerceDao()
        commerce.maskedNumberOf(userId, accountId) ?: throw IllegalArgumentException("That account isn't in your vault.")
        val ids = ids(fileIds)
        val hasAdjustment = BALANCE_ADJUSTMENT in commerce.externalTransactionIds(accountId)
        val chunks = ids.chunked(CHUNK)
        val found = chunks.sumOf { commerce.countByExternalIds(accountId, it, shared = false) }
        val shared = chunks.sumOf { commerce.countByExternalIds(accountId, it, shared = true) }
        val amount = chunks.sumOf { commerce.sumUnsharedByExternalIds(accountId, it) }
        return Removal(
            inFile = ids.size, found = found, amount = Math.round(amount * 100) / 100.0,
            balanceKept = found > 0 && hasAdjustment, shared = shared,
        )
    }

    private fun ids(fileIds: Collection<String>): List<String> = fileIds.filter { it != BALANCE_ADJUSTMENT }.distinct()

    companion object {
        /** SQLite's limit on bound values is 999; stay well under it. */
        private const val CHUNK = 500

        /** external_transaction_id of the one row per account that carries the balance from before the imported history. */
        const val BALANCE_ADJUSTMENT = "aism:balance-before-import"
        const val ADJUSTMENT_DESCRIPTION = "Balance before the imported transactions"
        /** IDs CsvBankFileReader makes from a row's contents (a CSV has no bank IDs). */
        private const val MADE_UP_CSV_ID = "csv:"
        private const val UNKNOWN_BANK = "My bank"
        private const val FAR_FUTURE = "9999-12-31"
    }
}

/** What the user says a transaction (or payee) is: [purpose] is null for money that isn't spending. */
enum class SpendingChoice(val purpose: BankAccountUse?, val categoryId: Long) {
    PERSONAL(BankAccountUse.PERSONAL, TxnCategories.PERSONAL_EXPENSE),
    BUSINESS(BankAccountUse.BUSINESS, TxnCategories.BUSINESS_EXPENSE),
    NOT_SPENDING(null, TxnCategories.TRANSFER),
}
