package com.app.aisheildme.namtran.tier2_vault.bankimport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import java.security.MessageDigest

/** Rules every bank file reader shares (OFX, CSV), so the same transaction gets the same type and ID. */
object BankTransactionRules {

    /**
     * The vault's type for a transaction. Banks often send a card payment or a transfer between one's
     * own accounts as a plain debit/credit, so the description decides those first: they are not
     * spending, and the Banking agent leaves them out of spending answers. [bankType] is the file's own
     * type word (OFX TRNTYPE, or a CSV "Type" column), when it has one.
     */
    fun type(bankType: String?, description: String, amount: Double): BankTransactionType {
        val d = description.lowercase()
        if (TRANSFER_WORDS.any { it in d }) return BankTransactionType.TRANSFER
        if (isCardPayment(description) || isLoanPayment(description)) return BankTransactionType.PAYMENT
        return when (bankType?.trim()?.uppercase()?.replace(' ', '_')) {
            "INT", "DIV", "INTEREST", "DIVIDEND" -> BankTransactionType.INTEREST
            "FEE", "SRVCHG", "FEE_TRANSACTION" -> BankTransactionType.FEE
            "XFER", "TRANSFER", "ACCT_XFER" -> BankTransactionType.TRANSFER
            "LOAN_PMT", "LOAN_PAYMENT" -> BankTransactionType.PAYMENT
            "PAYMENT" -> if (amount > 0) BankTransactionType.PAYMENT else BankTransactionType.DEBIT
            "CREDIT", "DEP", "DEPOSIT", "DIRECTDEP", "ACH_CREDIT" -> BankTransactionType.CREDIT
            "DEBIT", "POS", "ATM", "CHECK", "CASH", "DIRECTDEBIT", "REPEATPMT", "SALE", "DEBIT_CARD", "ACH_DEBIT" ->
                BankTransactionType.DEBIT
            else -> if (amount < 0) BankTransactionType.DEBIT else BankTransactionType.CREDIT
        }
    }

    /** Collapses runs of white space. */
    fun clean(s: String): String = s.replace(Regex("\\s+"), " ").trim()

    /**
     * Who was paid, for grouping: the merchant name, else the bank's description, without the long
     * reference numbers banks put in each one ("Online Payment 31579910608 To HL" and the next month's
     * "Online Payment 32011458822 To HL" are one payee). Short numbers stay: they are often part of
     * a name ("7-ELEVEN 3921", "ATT").
     */
    fun payeeOf(merchant: String?, description: String): String {
        val base = merchant?.takeIf { it.isNotBlank() } ?: description
        return clean(base.replace(REFERENCE_NUMBER, " ")).ifEmpty { clean(base) }
    }

    private val REFERENCE_NUMBER = Regex("""(?<![\w.])\d{6,}(?![\w])""")

    /** A short stable hash, for transaction IDs made from a transaction's contents. */
    fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    /**
     * Makes IDs for transactions whose file gives none, from their contents, numbered so two identical
     * charges on one day both stay ("…", "…#2"). The same file read again gives the same IDs, so a
     * repeated or overlapping import adds only what is new. One per account.
     */
    class MadeIds(private val prefix: String) {
        private val seen = mutableMapOf<String, Int>()
        fun next(contents: String): String {
            val base = prefix + hash(contents)
            val n = seen.merge(base, 1, Int::plus)!!
            return if (n == 1) base else "$base#$n"
        }
    }

    private val TRANSFER_WORDS = listOf("transfer to", "transfer from", "online transfer", "xfer to", "xfer from")
    private val CARD_PAYMENT_WORDS = listOf(
        "payment to chase card", "credit card payment", "card payment", "crcardpmt", "epayment",
        "payment thank you", "payment - thank you", "payment, thank you", "payment received", "autopay payment",
        // Chase checking pays its own card as "CHASE CREDIT CRD AUTOPAY" / "CHASE CREDIT CRD EPAY".
        "credit crd", "crd autopay", "card autopay", "crd epay", "card epay",
        // The card's side of an autopay ("AUTOMATIC PAYMENT - THANK"), and store cards ("AMZ_STORECRD_PMT").
        "automatic payment - thank", "storecrd_pmt",
    )

    /**
     * Paying off a credit card, seen from either side: money moved between the user's own accounts,
     * not spending (the purchases are counted on the card). Also used when reading rows saved before
     * a wording was known, so they need no re-import.
     */
    fun isCardPayment(description: String): Boolean = description.lowercase().let { d -> CARD_PAYMENT_WORDS.any { it in d } }

    private val LOAN_PAYMENT_WORDS = listOf("loan pmt", "loan pymt", "loan payment", "loan_pmt", "mortgage pmt", "mortgage payment", "mtg pmt")

    /**
     * Paying a loan (auto loan, mortgage) from the user's own account: money moved to the loan, not
     * spending (its interest is counted on the loan account, when that is imported). Payment wording
     * only, so a loan's own "interest" or "late fee" rows still count.
     */
    fun isLoanPayment(description: String): Boolean = description.lowercase().let { d -> LOAN_PAYMENT_WORDS.any { it in d } }
    /**
     * Money out that counts as spending. The user's own say comes first (a transaction or payee they
     * marked); otherwise transfers, card payments and the balance-before-import row are left out.
     */
    fun isSpending(t: BankTransactionRow): Boolean =
        t.amount < 0 && t.description != BankFileImporter.ADJUSTMENT_DESCRIPTION &&
            (t.counts_as_spending ?: (t.transaction_type != BankTransactionType.TRANSFER &&
                t.transaction_type != BankTransactionType.PAYMENT && !isCardPayment(t.description) && !isLoanPayment(t.description)))
}
