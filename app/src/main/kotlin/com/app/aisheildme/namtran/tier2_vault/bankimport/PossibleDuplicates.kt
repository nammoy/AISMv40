package com.app.aisheildme.namtran.tier2_vault.bankimport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankingTransactionEntity
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** One transaction of a draft: the account's [ImportedBankAccount.key] and the transaction's ID. */
data class TransactionKey(val accountKey: String, val externalId: String)

/**
 * A transaction in the file that is new by its ID but looks like one already in the vault: same
 * account, same amount, a date at most [DuplicateMatcher.MAX_DAYS] days apart and a similar payee.
 * The review screen shows these unticked, so they are saved only if the user says they're real; left
 * unticked, the vault's copy ([existingId]) takes the details the file adds (posted date, category, type).
 */
data class PossibleDuplicate(
    val key: TransactionKey,
    val incoming: ImportedBankTransaction,
    val existingDate: String,
    val existingDescription: String,
    val existingAmount: Double,
    /** banking_transaction_id of the vault's copy. */
    val existingId: Long = 0,
)

/**
 * Finds likely duplicates when the bank's ID can't: banks that give a pending and a posted charge
 * different IDs, the same account downloaded as QFX and later as CSV, or files with no IDs.
 *
 * Date + amount is never a key on its own (two identical coffees on one day are both real), so this
 * only flags; and each transaction in the vault vouches for at most one in the file.
 */
internal object DuplicateMatcher {

    const val MAX_DAYS = 3L

    /**
     * Pairs each of [fresh] (the file's transactions whose ID is not in the vault) with at most one of
     * [existing] (vault rows of the same account near those dates). A vault row whose ID is in
     * [fileIds] already matches its own transaction in the file, so it can't vouch for another.
     */
    fun match(
        fileIds: Set<String>,
        fresh: List<ImportedBankTransaction>,
        existing: List<BankingTransactionEntity>,
    ): List<Pair<ImportedBankTransaction, BankingTransactionEntity>> {
        val candidates = existing.filter { it.external_transaction_id == null || it.external_transaction_id !in fileIds }
        val pairs = buildList {
            for (t in fresh) {
                val day = parse(t.date) ?: continue
                for (e in candidates) {
                    if (abs(t.amount - e.amount) >= 0.005) continue
                    val other = parse(e.transaction_date) ?: continue
                    val apart = abs(ChronoUnit.DAYS.between(day, other))
                    if (apart > MAX_DAYS) continue
                    if (!similarPayee(t.merchant, t.description, e.merchant_name, e.description)) continue
                    add(Triple(t, e, apart))
                }
            }
        }
        // Closest dates first; each side used once.
        val usedIn = HashSet<String>()
        val usedExisting = HashSet<Long>()
        return pairs.sortedBy { it.third }.mapNotNull { (t, e, _) ->
            if (t.externalId in usedIn || e.banking_transaction_id in usedExisting) null
            else { usedIn += t.externalId; usedExisting += e.banking_transaction_id; t to e }
        }
    }

    /**
     * Payees are similar when they share a meaningful word ("NETFLIX.COM" and "Netflix.com 866-579"),
     * or start with the same 6 letters ("GREENBASKET" and "GREEN BASKET MKT"). When either side has
     * no usable name, amount and date decide.
     */
    fun similarPayee(merchantA: String?, descriptionA: String, merchantB: String?, descriptionB: String): Boolean {
        val a = words(merchantA) + words(descriptionA)
        val b = words(merchantB) + words(descriptionB)
        if (a.isEmpty() || b.isEmpty()) return true
        if (a.toSet().any { it in b }) return true
        // The payee's meaningful words run together, so "GREENBASKET" meets "GREEN BASKET".
        val ca = words(merchantA ?: descriptionA).joinToString("")
        val cb = words(merchantB ?: descriptionB).joinToString("")
        return ca.length >= 6 && cb.length >= 6 && ca.take(6) == cb.take(6)
    }

    private fun words(text: String?): List<String> =
        text.orEmpty().uppercase().split(NON_WORD)
            .filter { it.length >= 3 && !it.all(Char::isDigit) && it !in STOP_WORDS }

    private fun parse(date: String): LocalDate? = runCatching { LocalDate.parse(date.take(10)) }.getOrNull()

    private val NON_WORD = Regex("[^A-Z0-9]+")

    /** Words banks put on many unrelated transactions. */
    private val STOP_WORDS = setOf(
        "POS", "DEBIT", "CREDIT", "CARD", "CHECKCARD", "PURCHASE", "PAYMENT", "ONLINE", "WEB", "ACH",
        "RECURRING", "PENDING", "TRANSFER", "XFER", "WITHDRAWAL", "DEPOSIT", "VISA", "MASTERCARD",
        "THE", "AND", "INC", "LLC", "COM", "WWW", "USA",
    )
}
