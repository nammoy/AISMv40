package com.app.aisheildme.namtran.tier2_vault.qboimport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboTransactionType

/** Which QuickBooks Online report a file is. */
enum class QboReportKind(val title: String) {
    TRANSACTIONS("Transactions"),
    ACCOUNTS("Account list"),
    VENDORS("Vendor list"),
    CUSTOMERS("Customer list"),
}

/**
 * What one QuickBooks Online report export holds, read on the phone, before anything is saved: the
 * vault's form of it. Names (accounts, vendors, customers) are the keys a report gives; the importer
 * finds or adds them in the vault's qbo_* tables.
 */
data class QboImportDraft(
    val kind: QboReportKind,
    /** The company name from the report's first line, when it has one. */
    val companyName: String?,
    /** The report's own title and period ("Transaction Detail by Account", "January 1 - December 7, 2026"). */
    val reportTitle: String?,
    val period: String?,
    val accounts: List<QboDraftAccount> = emptyList(),
    val vendors: List<QboDraftParty> = emptyList(),
    val customers: List<QboDraftParty> = emptyList(),
    val transactions: List<QboDraftTransaction> = emptyList(),
    /** Rows left out, by why ("total rows" -> 12). */
    val skipped: Map<String, Int> = emptyMap(),
)

data class QboDraftAccount(
    val name: String,
    /** QuickBooks' account type ("Bank", "Expenses"); null when only a transaction named the account. */
    val type: String? = null,
    val detailType: String? = null,
    val active: Boolean = true,
)

data class QboDraftParty(
    val name: String,
    val email: String? = null,
    val phone: String? = null,
    val active: Boolean = true,
)

enum class QboPartyKind { VENDOR, CUSTOMER }

data class QboDraftTransaction(
    /** Made from the transaction's contents ("qbo:…"), so the same export imported again adds nothing. */
    val externalId: String,
    val date: String,
    val type: QboTransactionType,
    /** QuickBooks' own word ("Expense", "Bill Payment (Check)"). */
    val typeText: String,
    val number: String? = null,
    val name: String? = null,
    val partyKind: QboPartyKind? = null,
    val memo: String? = null,
    /** The transaction's size, always positive (the largest line). */
    val total: Double,
    val lines: List<QboDraftLine>,
)

/** One side of a transaction: the account and the amount as QuickBooks shows it under that account. */
data class QboDraftLine(
    val account: String?,
    val amount: Double,
    val description: String? = null,
)
