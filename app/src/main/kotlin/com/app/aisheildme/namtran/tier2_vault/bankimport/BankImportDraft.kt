package com.app.aisheildme.namtran.tier2_vault.bankimport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType

/**
 * What a bank file contains, read on the phone and not saved yet: [BankFileImporter] saves only the
 * accounts the user keeps. The same model serves every bank and every file format.
 *
 * Amounts follow the vault's rule: signed from the account holder's side, money out is negative
 * (for a credit card a purchase is negative and a payment positive). Dates are plain "yyyy-MM-dd".
 */
data class BankImportDraft(
    /** The bank's name as the file gives it, or a guess from the file name; null when unknown. */
    val institution: String?,
    /** "OFX 1.x (SGML)", "OFX 2.x (XML)". */
    val format: String,
    val accounts: List<ImportedBankAccount>,
    /** What the file holds that this version doesn't import, e.g. "investment trades" to 12. */
    val skipped: Map<String, Int> = emptyMap(),
) {
    val isEmpty: Boolean get() = accounts.isEmpty()
    val accountKeys: List<String> get() = accounts.map { it.key }
}

data class ImportedBankAccount(
    /** Unique within the draft; what the review screen ticks. */
    val key: String,
    val type: BankAccountType,
    /** The last 4 characters of the account number: the only part that is ever kept. */
    val last4: String,
    val currency: String,
    val transactions: List<ImportedBankTransaction>,
    /** The bank's own balance (for an investment account: cash plus holdings), and its date. */
    val balance: Double? = null,
    val balanceAsOf: String? = null,
    /** The period the file covers, when it says. */
    val startDate: String? = null,
    val endDate: String? = null,
) {
    /** "****1234", how the vault stores the number (bank_account.masked_account_number). */
    val maskedNumber: String get() = "****$last4"

    /** "Checking ****1234". */
    val label: String get() = type.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() } + " " + maskedNumber
}

data class ImportedBankTransaction(
    /** The bank's ID for the transaction (OFX FITID), or one made from its contents when the file has none. */
    val externalId: String,
    /** When it happened (the purchase date); the posted date when the file gives only that. */
    val date: String,
    val type: BankTransactionType,
    val description: String,
    val amount: Double,
    val merchant: String? = null,
    /** When the bank posted it, when the file gives that separately. */
    val postedDate: String? = null,
    /** The bank's own category ("Food & Drink"), when the file has one. */
    val category: String? = null,
    /** The bank's own type word ("Sale", "Return", OFX "POS"); [type] is the vault's reading of it. */
    val bankType: String? = null,
    /** Business or personal for this transaction, when the file says (QuickBooks' Purpose column). */
    val purpose: BankAccountUse? = null,
)
