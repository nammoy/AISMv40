package com.app.aisheildme.namtran.tier4_vendor.qbo

import com.app.aisheildme.namtran.tier2_vault.bankimport.BankTransactionRules
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboTransactionType
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboDraftAccount
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboDraftLine
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboDraftParty
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboDraftTransaction
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboImportDraft
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboPartyKind
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboReportKind
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFileReader
import com.app.aisheildme.namtran.tier4_vendor.csv.DateOrder
import com.app.aisheildme.namtran.tier4_vendor.ofx.BankFileException
import kotlin.math.abs

/**
 * Reads QuickBooks Online report exports (Excel or CSV, as rows) into a [QboImportDraft]:
 *
 * - Transactions: "Transaction Detail by Account" / "General Ledger" (rows grouped under an account
 *   heading, each side of a transaction under its own account) and "Transaction List by Date"
 *   (one row per transaction, with Account and Split columns).
 * - "Account List", "Vendor Contact List", "Customer Contact List".
 *
 * A report has the company name, the report's title and its period on the first lines, then a header
 * row; headings, "Total for …" rows and the footer ("Accrual Basis …") are skipped. Columns are found
 * by their names, so a report with columns added, removed or moved still reads. Exports carry no
 * QuickBooks IDs, so transactions get IDs made from their contents: the same export imported again
 * adds nothing.
 */
class QboReportReader {

    /** Which report the rows are, or null when they aren't a QuickBooks Online report. */
    fun detect(rows: List<List<String>>): QboReportKind? {
        val top = rows.take(TITLE_ROWS).flatten().map(CsvBankFileReader::norm).filter { it.isNotEmpty() }
        TITLES.forEach { (title, kind) -> if (top.any { it == title }) return kind }
        val header = headerRow(rows)?.let { rows[it].map(CsvBankFileReader::norm) } ?: return null
        return if ("transaction type" in header && ("split" in header || "split account" in header)) QboReportKind.TRANSACTIONS else null
    }

    fun read(rows: List<List<String>>, fileName: String = "the file"): QboImportDraft {
        val kind = detect(rows) ?: throw BankFileException("\"$fileName\" isn't a QuickBooks Online report this app reads.")
        val h = headerRow(rows) ?: throw BankFileException("No column headings were found in \"$fileName\".")
        val title = rows.take(h).flatten().map { it.trim() }.filter { it.isNotEmpty() }
        val reportTitle = title.firstOrNull { CsvBankFileReader.norm(it) in TITLES.keys }
        val company = title.firstOrNull { it != reportTitle && !looksLikePeriod(it) }
        val period = title.firstOrNull(::looksLikePeriod)
        val base = QboImportDraft(kind = kind, companyName = company, reportTitle = reportTitle, period = period)
        val header = rows[h].map(CsvBankFileReader::norm)
        val data = rows.drop(h + 1)
        return when (kind) {
            QboReportKind.TRANSACTIONS -> transactions(base, header, data)
            QboReportKind.ACCOUNTS -> accounts(base, header, data)
            QboReportKind.VENDORS -> base.copy(vendors = parties(header, data, VENDOR_NAME))
            QboReportKind.CUSTOMERS -> base.copy(customers = parties(header, data, CUSTOMER_NAME))
        }
    }

    // ---- Header ----

    /** The first row in the top 30 with at least two known column names. */
    private fun headerRow(rows: List<List<String>>): Int? = (0 until minOf(rows.size, 30)).firstOrNull { i ->
        rows[i].map(CsvBankFileReader::norm).count { it in ALL_HEADERS } >= 2
    }

    private fun col(header: List<String>, names: List<String>): Int? =
        names.firstNotNullOfOrNull { n -> header.indexOf(n).takeIf { it >= 0 } }

    private fun looksLikePeriod(s: String): Boolean =
        PERIOD.containsMatchIn(s) && (s.contains('-') || s.contains("through", ignoreCase = true) || s.startsWith("As of", ignoreCase = true))

    // ---- Transactions ----

    private class Entry(
        val date: String, val typeText: String, val num: String?, val name: String?, val memo: String?,
        val account: String?, val amount: Double,
    ) {
        val key get() = "$date|${typeText.lowercase()}|${num.orEmpty()}|${name.orEmpty().lowercase()}|${"%.2f".format(abs(amount))}"
    }

    private fun transactions(base: QboImportDraft, header: List<String>, data: List<List<String>>): QboImportDraft {
        val date = col(header, DATE) ?: throw BankFileException("This QuickBooks report has no Date column.")
        val type = col(header, TYPE)
        val num = col(header, NUM)
        val name = col(header, NAME)
        val memo = col(header, MEMO)
        val account = col(header, ACCOUNT)
        val split = col(header, SPLIT)
        val amount = col(header, AMOUNT)
        val debit = col(header, DEBIT)
        val credit = col(header, CREDIT)
        if (amount == null && debit == null && credit == null) throw BankFileException("This QuickBooks report has no Amount column.")

        val entries = ArrayList<Entry>()
        val skipped = sortedMapOf<String, Int>()
        fun skip(why: String) { skipped.merge(why, 1, Int::plus) }
        var section: String? = null
        var sawSections = false
        for (row in data) {
            fun cell(i: Int?) = i?.let { row.getOrNull(it)?.trim() }.orEmpty()
            val first = row.firstOrNull { it.isNotBlank() }?.trim() ?: continue
            val dateText = cell(date)
            // QuickBooks Online (US) writes 01/15/2026; Excel date cells arrive as 2026-01-15.
            val iso = CsvBankFileReader.date(dateText, DateOrder.MDY)
            if (iso == null) {
                val lower = first.lowercase()
                when {
                    lower.startsWith("total") -> skip("total rows")
                    lower.startsWith("beginning balance") || lower.startsWith("opening balance") -> Unit
                    isFooterOrTotal(first) -> Unit
                    row.count { it.isNotBlank() } == 1 || cell(amount).isEmpty() && cell(debit).isEmpty() && cell(credit).isEmpty() -> {
                        section = first; sawSections = true
                    }
                    else -> skip("rows without a date")
                }
                continue
            }
            val value = if (amount != null) CsvBankFileReader.amount(cell(amount)) else {
                val d = CsvBankFileReader.amount(cell(debit))
                val c = CsvBankFileReader.amount(cell(credit))
                if (d == null && c == null) null else abs(d ?: 0.0) - abs(c ?: 0.0)
            }
            if (value == null) { skip("rows without an amount"); continue }
            val typeText = cell(type).ifEmpty { "Transaction" }
            val acct = cell(account).ifEmpty { section }?.let(::cleanAccount)
            val e = Entry(iso, typeText, cell(num).ifEmpty { null }, cell(name).ifEmpty { null }, cell(memo).ifEmpty { null }, acct, round(value))
            entries += e
            // One row per transaction (Transaction List by Date): the Split column is the other side.
            val other = cell(split).let(::cleanAccount)
            if (!sawSections && account != null && other.isNotEmpty() && !other.equals("-split-", ignoreCase = true) && other != acct) {
                entries += Entry(e.date, e.typeText, e.num, e.name, e.memo, other, -e.amount)
            }
        }
        return base.copy(transactions = group(entries), skipped = skipped)
    }

    /**
     * Rows that are the sides of one transaction (same date, type, number, name and size) become its
     * lines. Two identical transactions on one day each have one line per account, so the n-th row of
     * each account goes to the n-th transaction.
     */
    private fun group(entries: List<Entry>): List<QboDraftTransaction> {
        val ids = BankTransactionRules.MadeIds("qbo:")
        val out = ArrayList<QboDraftTransaction>()
        for ((key, sides) in entries.groupBy { it.key }) {
            val byAccount = sides.groupBy { it.account }
            val count = byAccount.values.maxOf { it.size }
            for (i in 0 until count) {
                val lines = byAccount.values.mapNotNull { it.getOrNull(i) }
                val head = lines.first()
                val typeWord = head.typeText
                out += QboDraftTransaction(
                    externalId = ids.next(key),
                    date = head.date,
                    type = type(typeWord),
                    typeText = typeWord,
                    number = head.num,
                    name = head.name,
                    partyKind = head.name?.let { party(typeWord) },
                    memo = lines.firstNotNullOfOrNull { it.memo },
                    total = lines.maxOf { abs(it.amount) },
                    lines = lines.map { QboDraftLine(it.account, it.amount, it.memo) },
                )
            }
        }
        return out.sortedByDescending { it.date }
    }

    // ---- Lists ----

    private fun accounts(base: QboImportDraft, header: List<String>, data: List<List<String>>): QboImportDraft {
        val name = col(header, ACCOUNT_NAME) ?: throw BankFileException("This account list has no Account column.")
        val type = col(header, ACCOUNT_TYPE)
        val detail = col(header, DETAIL_TYPE)
        val accounts = data.mapNotNull { row ->
            val n = row.getOrNull(name)?.trim().orEmpty()
            if (n.isEmpty() || isFooterOrTotal(n)) return@mapNotNull null
            QboDraftAccount(
                name = cleanAccount(n),
                type = type?.let { row.getOrNull(it)?.trim() }?.ifEmpty { null },
                detailType = detail?.let { row.getOrNull(it)?.trim() }?.ifEmpty { null },
            )
        }.distinctBy { it.name.lowercase() }
        return base.copy(accounts = accounts)
    }

    private fun parties(header: List<String>, data: List<List<String>>, names: List<String>): List<QboDraftParty> {
        val name = col(header, names) ?: throw BankFileException("This contact list has no name column.")
        val email = col(header, EMAIL)
        val phone = col(header, PHONE)
        return data.mapNotNull { row ->
            val n = row.getOrNull(name)?.trim().orEmpty()
            if (n.isEmpty() || isFooterOrTotal(n)) return@mapNotNull null
            QboDraftParty(
                name = n,
                email = email?.let { row.getOrNull(it)?.trim() }?.ifEmpty { null },
                phone = phone?.let { row.getOrNull(it)?.trim() }?.ifEmpty { null },
            )
        }.distinctBy { it.name.lowercase() }
    }

    /** "Total …" rows, the basis footer, and the "Monday, December 7, 2026 09:16 AM GMT-08:00" printed-at line. */
    private fun isFooterOrTotal(s: String): Boolean = s.lowercase().let { l ->
        l.startsWith("total") || FOOTER.any { l.startsWith(it) } || (PERIOD.containsMatchIn(s) && PRINTED_AT.containsMatchIn(s))
    }

    companion object {
        private const val TITLE_ROWS = 6

        private val TITLES = mapOf(
            "transaction detail by account" to QboReportKind.TRANSACTIONS,
            "transaction list by date" to QboReportKind.TRANSACTIONS,
            "transaction report" to QboReportKind.TRANSACTIONS,
            "general ledger" to QboReportKind.TRANSACTIONS,
            "account list" to QboReportKind.ACCOUNTS,
            "chart of accounts" to QboReportKind.ACCOUNTS,
            "vendor contact list" to QboReportKind.VENDORS,
            "vendor list" to QboReportKind.VENDORS,
            "customer contact list" to QboReportKind.CUSTOMERS,
            "customer list" to QboReportKind.CUSTOMERS,
        )

        private val DATE = listOf("date", "transaction date", "txn date")
        private val TYPE = listOf("transaction type", "type")
        private val NUM = listOf("num", "no", "number", "ref no")
        private val NAME = listOf("name", "payee", "customer vendor")
        private val MEMO = listOf("memo description", "memo", "description", "line description")
        private val ACCOUNT = listOf("account", "distribution account", "account name", "account full name")
        private val SPLIT = listOf("split", "split account")
        private val AMOUNT = listOf("amount", "net amount")
        private val DEBIT = listOf("debit")
        private val CREDIT = listOf("credit")
        private val ACCOUNT_NAME = listOf("account", "full name", "account name", "name")
        private val ACCOUNT_TYPE = listOf("type", "account type")
        private val DETAIL_TYPE = listOf("detail type", "account detail type")
        private val VENDOR_NAME = listOf("vendor", "vendor name", "display name", "full name", "name")
        private val CUSTOMER_NAME = listOf("customer", "customer name", "display name", "full name", "name")
        private val EMAIL = listOf("email", "email address")
        private val PHONE = listOf("phone numbers", "phone", "phone number", "mobile")
        private val ALL_HEADERS = (DATE + TYPE + NUM + NAME + MEMO + ACCOUNT + SPLIT + AMOUNT + DEBIT + CREDIT +
            ACCOUNT_TYPE + DETAIL_TYPE + VENDOR_NAME + CUSTOMER_NAME + EMAIL + PHONE + listOf("balance", "posting")).toSet()

        private val FOOTER = listOf("accrual basis", "cash basis")
        private val PERIOD = Regex("""(?i)\b(19|20)\d{2}\b""")
        private val PRINTED_AT = Regex("""\b\d{1,2}:\d{2}\s?(AM|PM)\b|GMT""")

        private fun round(v: Double) = Math.round(v * 100) / 100.0

        /** "Chase Checking (1214)" stays; leading/trailing spaces and a trailing " - n" counter don't. */
        internal fun cleanAccount(s: String): String = s.trim().replace(Regex("\\s+"), " ")

        internal fun type(word: String): QboTransactionType {
            val w = word.lowercase()
            return when {
                w.startsWith("invoice") -> QboTransactionType.INVOICE
                w.startsWith("bill payment") || w == "payment" || w.startsWith("receive payment") -> QboTransactionType.PAYMENT
                w.startsWith("bill") -> QboTransactionType.BILL
                w == "expense" || w == "check" || w.contains("credit card expense") || w == "cash expense" -> QboTransactionType.EXPENSE
                w.startsWith("journal") -> QboTransactionType.JOURNAL_ENTRY
                w.startsWith("sales receipt") -> QboTransactionType.SALES_RECEIPT
                w.startsWith("purchase") -> QboTransactionType.PURCHASE
                else -> QboTransactionType.OTHER
            }
        }

        /** Who the Name of a transaction is, from its type; null when the type doesn't say (deposits, transfers, journal entries). */
        internal fun party(word: String): QboPartyKind? {
            val w = word.lowercase()
            return when {
                VENDOR_TYPES.any { w.startsWith(it) } -> QboPartyKind.VENDOR
                CUSTOMER_TYPES.any { w.startsWith(it) } -> QboPartyKind.CUSTOMER
                else -> null
            }
        }

        private val VENDOR_TYPES = listOf(
            "expense", "check", "bill", "purchase", "credit card expense", "credit card credit", "vendor credit", "cash expense",
        )
        private val CUSTOMER_TYPES = listOf("invoice", "payment", "receive payment", "sales receipt", "credit memo", "refund", "estimate")
    }
}
