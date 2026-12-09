package com.app.aisheildme.namtran.tier2_vault.bankimport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/**
 * The card payment check: each payment from a bank account to a credit card, paired with the
 * payment the card shows (same amount, a few days apart), and, for a card whose statement closing
 * day the user gave, each statement's new purchases (less returns) next to what was paid for it.
 *
 * A file download has no statement dates or balances, so a statement is worked out from the closing
 * day: it runs from the day after the previous closing to its own closing, and is paid by the card
 * payments after it, up to the next closing. When the card's imported transactions start inside that
 * cycle, the total can't be checked and the statement says so. Read only.
 */
object CardPayments {

    /** A card account the user has: its id, a name to show, and its statement closing day (1-31) when given. */
    data class Card(val accountId: Long, val name: String, val closingDay: Int?)

    /**
     * One payment to a card. [bankDate]/[bankAccount] are the bank side (null: paid from an account not
     * imported); [cardDate]/[card] the card side (null: a card not imported).
     */
    data class Transfer(
        val amount: Double,
        val bankDate: String?,
        val bankAccount: String?,
        val cardDate: String?,
        val card: String?,
        val cardAccountId: Long?,
    ) {
        val date: String get() = bankDate ?: cardDate.orEmpty()
    }

    enum class Status {
        /** What was paid equals the statement's new purchases less returns. */
        MATCHES,

        /** They differ: a balance carried from before, interest or fees, or a partial or extra payment. */
        DIFFERS,

        /** They differ, and the card's imported transactions start after the cycle began, so the total can't be checked. */
        PARTLY_IMPORTED,
    }

    data class Statement(
        val cardAccountId: Long,
        val card: String,
        /** The cycle's first day and its closing day (ISO dates). */
        val cycleStart: String,
        val closing: String,
        /** New purchases less returns in the cycle (positive: owed). */
        val charges: Double,
        /** Card payments after the closing, up to the next one. */
        val paid: Double,
        val payments: List<Transfer>,
        val status: Status,
        /** The card's first imported transaction date. */
        val importedFrom: String?,
    ) {
        val difference: Double get() = round2(paid - charges)
    }

    data class Report(val transfers: List<Transfer>, val statements: List<Statement>, val cards: List<Card>)

    /** Bank and card sides of one payment are at most this many days apart. */
    const val MAX_DAYS = 7L

    fun check(cards: List<Card>, rows: List<BankTransactionRow>): Report {
        val byId = cards.associateBy { it.accountId }
        val real = rows.filter { it.description != BankFileImporter.ADJUSTMENT_DESCRIPTION }
        val cardSide = real.filter { it.bank_account_id in byId && it.amount > 0 && isPayment(it) }.sortedBy { it.transaction_date }
        val bankSide = real.filter { it.bank_account_id !in byId && it.amount < 0 && isPayment(it) }.sortedBy { it.transaction_date }

        // Pair each bank payment with the closest unpaired card payment of the same amount.
        val used = HashSet<Long>()
        val transfers = mutableListOf<Transfer>()
        val transferOfCardRow = HashMap<Long, Transfer>()
        for (b in bankSide) {
            val c = cardSide
                .filter { it.banking_transaction_id !in used && cents(it.amount) == cents(-b.amount) && days(b.transaction_date, it.transaction_date) <= MAX_DAYS }
                .minByOrNull { days(b.transaction_date, it.transaction_date) }
            val t = Transfer(
                amount = -b.amount, bankDate = b.transaction_date, bankAccount = nameOf(b),
                cardDate = c?.transaction_date, card = c?.let { byId.getValue(it.bank_account_id).name }, cardAccountId = c?.bank_account_id,
            )
            transfers += t
            c?.let { used += it.banking_transaction_id; transferOfCardRow[it.banking_transaction_id] = t }
        }
        for (c in cardSide.filter { it.banking_transaction_id !in used }) {
            val t = Transfer(c.amount, null, null, c.transaction_date, byId.getValue(c.bank_account_id).name, c.bank_account_id)
            transfers += t
            transferOfCardRow[c.banking_transaction_id] = t
        }

        val statements = cards.filter { it.closingDay != null }.flatMap { card ->
            val day = card.closingDay!!
            val mine = real.filter { it.bank_account_id == card.accountId }
            val first = mine.minOfOrNull { it.transaction_date }
            val paymentIds = cardSide.filter { it.bank_account_id == card.accountId }.mapTo(HashSet()) { it.banking_transaction_id }
            cardSide.filter { it.bank_account_id == card.accountId }
                .groupBy { closingBefore(LocalDate.parse(it.transaction_date), day) }
                .map { (closing, payments) ->
                    val start = closingBefore(closing, day).plusDays(1)
                    val charges = -mine.filter {
                        it.banking_transaction_id !in paymentIds && it.transaction_date >= start.toString() && it.transaction_date <= closing.toString()
                    }.sumOf { it.amount }
                    val paid = payments.sumOf { it.amount }
                    // To the cent is proof enough the cycle is all there, even when its first days had no purchases.
                    val status = when {
                        abs(paid - charges) < 0.005 -> Status.MATCHES
                        first == null || first > start.toString() -> Status.PARTLY_IMPORTED
                        else -> Status.DIFFERS
                    }
                    Statement(
                        cardAccountId = card.accountId, card = card.name, cycleStart = start.toString(), closing = closing.toString(),
                        charges = round2(charges), paid = round2(paid), payments = payments.map { transferOfCardRow.getValue(it.banking_transaction_id) },
                        status = status, importedFrom = first,
                    )
                }
        }.sortedByDescending { it.closing }

        return Report(transfers.sortedByDescending { it.date }, statements, cards)
    }

    /** Paying off a card, from either side (the same words as for spending, or the file's own type). */
    private fun isPayment(t: BankTransactionRow): Boolean =
        t.transaction_type == BankTransactionType.PAYMENT || BankTransactionRules.isCardPayment(t.description) ||
            t.bank_type.equals("payment", ignoreCase = true)

    /** The latest statement closing strictly before [date], for closing day [day] (the month's last day when shorter). */
    fun closingBefore(date: LocalDate, day: Int): LocalDate {
        fun closingIn(month: LocalDate) = month.withDayOfMonth(minOf(day, month.lengthOfMonth()))
        val thisMonth = closingIn(date)
        return if (thisMonth < date) thisMonth else closingIn(date.minusMonths(1).withDayOfMonth(1))
    }

    private fun nameOf(t: BankTransactionRow) = t.account_name?.takeIf { it.isNotBlank() } ?: "your bank account"
    private fun cents(amount: Double) = Math.round(amount * 100)
    private fun days(a: String, b: String) = abs(ChronoUnit.DAYS.between(LocalDate.parse(a), LocalDate.parse(b)))
    private fun round2(x: Double) = Math.round(x * 100) / 100.0
}
