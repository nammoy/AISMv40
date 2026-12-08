package com.app.aisheildme.namtran.tier4_vendor.csv

import com.app.aisheildme.namtran.tier2_vault.bankimport.BankImportDraft
import com.app.aisheildme.namtran.tier2_vault.bankimport.BankTransactionRules
import com.app.aisheildme.namtran.tier2_vault.bankimport.ImportedBankAccount
import com.app.aisheildme.namtran.tier2_vault.bankimport.ImportedBankTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier4_vendor.ofx.BankFileException
import com.app.aisheildme.namtran.tier4_vendor.xlsx.XlsxReader
import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import kotlin.math.abs

/** How dates are written in a file: 11/30/2026, 30/11/2026 or 2026-11-30. */
enum class DateOrder { MDY, DMY, YMD }

/**
 * Which column holds what in a bank's CSV download. Column numbers start at 0. A file has either one
 * [amount] column or separate [debit] (money out) and [credit] (money in) columns. Holds no data
 * from the file, only its shape, so it can be remembered per bank layout ([CsvLayoutStore]).
 */
@Serializable
data class CsvLayout(
    /** When it happened (a "Transaction Date"), or the only date the file has. */
    val date: Int,
    val description: Int,
    /** A separate posted date ("Post Date"), when the file has both. */
    val postDate: Int? = null,
    /** The bank's own category ("Food & Drink"). */
    val category: Int? = null,
    val amount: Int? = null,
    val debit: Int? = null,
    val credit: Int? = null,
    val balance: Int? = null,
    val type: Int? = null,
    val memo: Int? = null,
    /** A "Status" column (Pending / Cleared): pending rows are left out, the bank may still change them. */
    val status: Int? = null,
    /** A card or account number column (some card exports): only its last 4 is ever used. */
    val number: Int? = null,
    /** Who was paid or paid in, when the file has it apart from the bank's description (QuickBooks' From/To). */
    val payee: Int? = null,
    /** Business or Personal per row (QuickBooks' Purpose). */
    val purpose: Int? = null,
    val dateOrder: DateOrder = DateOrder.MDY,
    /** One amount column with money out shown as positive (most card exports, e.g. a $25 purchase = 25.00). */
    val moneyOutPositive: Boolean = false,
) {
    val oneAmountColumn: Boolean get() = amount != null
    val isComplete: Boolean get() = amount != null || debit != null || credit != null

    fun fits(columns: Int): Boolean =
        listOfNotNull(date, description, postDate, category, amount, debit, credit, balance, type, memo, status, number, payee, purpose).all { it in 0 until columns }
}

/** The account a CSV file belongs to: the file doesn't say, so the user picks or describes it. */
data class CsvAccount(
    val type: BankAccountType,
    val last4: String,
    val currency: String = "USD",
    /** The bank's current balance, when the user typed it (used only when the file has no balance column). */
    val balance: Double? = null,
)

/** How well a layout reads a file: what [CsvBankFile.check] found. */
data class LayoutCheck(
    /** Rows read as a transaction. */
    val read: Int,
    /** Rows that should be (not blank, not pending). */
    val expected: Int,
    /** At least half the descriptions have letters (not the amount or a date column picked by mistake). */
    val descriptionIsText: Boolean,
    /** No column is used twice for the date, description and amount(s). */
    val distinct: Boolean,
    /** Share of neighbouring rows whose balance change equals the amount, or null without a balance column. */
    val balanceAgreement: Double?,
) {
    /** Good enough to suggest: reads at least 80% of the rows, with text descriptions. */
    val usable: Boolean get() = read > 0 && read >= expected * 0.8 && descriptionIsText && distinct &&
        (balanceAgreement == null || balanceAgreement >= 0.5)
}

/** A CSV file read on the phone: its rows, where the header is, and the rules' best guess of its layout. */
class CsvBankFile internal constructor(
    val fileName: String,
    val rows: List<List<String>>,
    /** Index of the header row, or -1 when the file has none. */
    val headerRow: Int,
    /** The rules' guess, or null when they found no date and amount columns (on-device AI may still find them). */
    val guessOrNull: CsvLayout?,
) {
    /** The rules' guess; throws the usual "no date and amount columns" message when there is none. */
    val guess: CsvLayout get() = guessOrNull ?: throw BankFileException(CsvBankFileReader.noColumnsMessage(fileName))

    val columnCount: Int = rows.maxOfOrNull { it.size } ?: 0

    /** Up to [n] non-blank rows under the header, as they are in the file. */
    fun samples(n: Int): List<List<String>> = dataRows.filter { r -> r.any { it.isNotBlank() } }.take(n)

    /** The date order the values of [column] are written in (decided from the values, never by a model). */
    fun dateOrderOf(column: Int): DateOrder = CsvBankFileReader.dateOrder(dataRows.map { it.getOrNull(column).orEmpty() })

    /**
     * Checks [layout] against every row: how many it reads, whether descriptions are text, and, with a
     * balance column, whether each balance change equals the row's amount (which also proves the sign).
     */
    fun check(layout: CsvLayout): LayoutCheck {
        if (!layout.fits(columnCount) || !layout.isComplete) return LayoutCheck(0, 1, false, false, null)
        val core = listOfNotNull(layout.date, layout.description, layout.amount, layout.debit, layout.credit)
        val reading = read(layout)
        val ts = reading.transactions
        val expected = dataRows.count { r -> r.any { it.isNotBlank() } } - reading.pending
        val text = ts.isEmpty() || ts.count { t -> t.merchant.orEmpty().any(Char::isLetter) } * 2 >= ts.size
        return LayoutCheck(ts.size, expected, text, core.size == core.toSet().size, balanceAgreement(reading))
    }

    /** Newest-first: balance(i) - balance(i+1) = amount(i). Oldest-first: balance(i+1) - balance(i) = amount(i+1). Best of both. */
    private fun balanceAgreement(reading: Reading): Double? {
        val rs = reading.rows.filter { it.second != null }
        if (rs.size < 3) return null
        val pairs = rs.zipWithNext()
        fun share(test: (Pair<ImportedBankTransaction, Double?>, Pair<ImportedBankTransaction, Double?>) -> Boolean) =
            pairs.count { (a, b) -> test(a, b) }.toDouble() / pairs.size
        fun same(x: Double, y: Double) = abs(x - y) < 0.011
        return maxOf(
            share { a, b -> same(a.second!! - b.second!!, a.first.amount) },
            share { a, b -> same(b.second!! - a.second!!, b.first.amount) },
        )
    }

    /** Identifies the bank's layout (its header names), so a confirmed layout can be found again. */
    val signature: String = if (headerRow >= 0) {
        "h:" + BankTransactionRules.hash(rows[headerRow].joinToString("|") { CsvBankFileReader.norm(it) })
    } else {
        "n:$columnCount"
    }

    private val dataRows: List<List<String>> get() = rows.drop(headerRow + 1)

    /** A name for each column: its header, or "Column 3 (e.g. 11/30/2026)" when the file has none. */
    val columnNames: List<String> = (0 until columnCount).map { i ->
        val header = rows.getOrNull(headerRow)?.getOrNull(i)?.trim().orEmpty()
        header.ifEmpty {
            val sample = dataRows.firstNotNullOfOrNull { r -> r.getOrNull(i)?.trim()?.takeIf { it.isNotEmpty() } }
            "Column ${i + 1}" + (sample?.let { " (e.g. ${it.take(24)})" } ?: "")
        }
    }

    /**
     * The last 4 of the card or account number: the one a number column names most often, else the
     * digits right after the bank's name in the file name ("Chase1214_Activity_20261204.csv" -> "1214").
     */
    fun numberHint(layout: CsvLayout): String? {
        val col = layout.number ?: return FILE_NAME_NUMBER.find(fileName.substringAfterLast('/'))?.groupValues?.get(1)
        return dataRows.mapNotNull { r -> r.getOrNull(col)?.filter { it.isLetterOrDigit() }?.takeIf { it.length >= 4 }?.takeLast(4) }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
    }

    /** What [layout] reads from the file: transactions newest first, and how many rows it couldn't read. */
    fun read(layout: CsvLayout): Reading {
        val ids = BankTransactionRules.MadeIds("csv:")
        val out = ArrayList<Pair<ImportedBankTransaction, Double?>>()
        var unreadable = 0
        var pending = 0
        for (row in dataRows) {
            if (row.all { it.isBlank() }) continue
            fun cell(i: Int?) = i?.let { row.getOrNull(it)?.trim() }.orEmpty()
            if (layout.status != null && cell(layout.status).equals("pending", ignoreCase = true)) { pending++; continue }
            val date = CsvBankFileReader.date(cell(layout.date), layout.dateOrder)
            val posted = layout.postDate?.let { CsvBankFileReader.date(cell(it), layout.dateOrder) }
            val amount = if (layout.oneAmountColumn) {
                CsvBankFileReader.amount(cell(layout.amount))?.let { if (layout.moneyOutPositive) -it else it }
            } else {
                val moneyOut = CsvBankFileReader.amount(cell(layout.debit))
                val moneyIn = CsvBankFileReader.amount(cell(layout.credit))
                if (moneyOut == null && moneyIn == null) null else abs(moneyIn ?: 0.0) - abs(moneyOut ?: 0.0)
            }
            val name = BankTransactionRules.clean(cell(layout.description))
            if (date == null || amount == null || name.isEmpty()) { unreadable++; continue }
            val memo = BankTransactionRules.clean(cell(layout.memo)).takeIf { it.isNotEmpty() && !it.equals(name, ignoreCase = true) }
            val description = listOfNotNull(name, memo).joinToString(" · ")
            val rounded = Math.round(amount * 100) / 100.0
            val bankType = cell(layout.type).ifEmpty { null }
            val category = cell(layout.category).ifEmpty { null }
            val payee = BankTransactionRules.clean(cell(layout.payee)).ifEmpty { null }
            val t = ImportedBankTransaction(
                // From the posted date when there is one, so the ID doesn't change with which date is shown as "the" date.
                externalId = ids.next("${posted ?: date}|$rounded|$description"),
                date = date,
                // QuickBooks files a move between the user's own accounts under that account ("Nam CHECKING (8660)").
                type = if (category != null && CsvBankFileReader.ACCOUNT_CATEGORY.containsMatchIn(category)) {
                    BankTransactionType.TRANSFER
                } else {
                    BankTransactionRules.type(bankType, description, rounded)
                },
                description = description,
                amount = rounded,
                merchant = payee ?: name,
                postedDate = posted,
                category = category,
                bankType = bankType,
                purpose = CsvBankFileReader.purpose(cell(layout.purpose)),
            )
            out += t to layout.balance?.let { CsvBankFileReader.amount(cell(it)) }
        }
        return Reading(out, unreadable, pending)
    }

    /** The file as a draft for the review screen and [com.app.aisheildme.namtran.tier2_vault.bankimport.BankFileImporter]. */
    fun toDraft(layout: CsvLayout, account: CsvAccount): BankImportDraft {
        val reading = read(layout)
        if (reading.transactions.isEmpty()) {
            throw BankFileException("No transactions could be read from \"$fileName\" with these columns.")
        }
        val dates = reading.transactions.map { it.date }
        // The bank's balance after the newest row: in a newest-first file that is the first row of the
        // newest day, in an oldest-first file the last one.
        val newestFirst = dates.first() > dates.last()
        val withBalance = reading.rows.filter { it.second != null }
        val newest = withBalance.maxOfOrNull { it.first.date }
        val balanceRow = newest?.let { d ->
            val sameDay = withBalance.filter { it.first.date == d }
            if (newestFirst) sameDay.first() else sameDay.last()
        }
        val (balance, asOf) = when {
            balanceRow != null -> balanceRow.second to balanceRow.first.date
            account.balance != null -> account.balance to dates.max()
            else -> null to null
        }
        val skipped = sortedMapOf<String, Int>()
        if (reading.unreadable > 0) skipped["rows that couldn't be read"] = reading.unreadable
        if (reading.pending > 0) skipped["pending transactions"] = reading.pending
        return BankImportDraft(
            institution = CsvBankFileReader.institutionFromFileName(fileName),
            format = "CSV",
            accounts = listOf(
                ImportedBankAccount(
                    key = "a0", type = account.type, last4 = account.last4, currency = account.currency,
                    transactions = reading.transactions.sortedByDescending { it.date },
                    balance = balance, balanceAsOf = asOf, startDate = dates.min(), endDate = dates.max(),
                ),
            ),
            skipped = skipped,
        )
    }

    private companion object {
        val FILE_NAME_NUMBER = Regex("""^[A-Za-z]{3,}(\d{4})(?:[_\-. ]|$)""")
    }

    class Reading internal constructor(
        internal val rows: List<Pair<ImportedBankTransaction, Double?>>,
        val unreadable: Int,
        val pending: Int,
    ) {
        /** In file order. */
        val transactions: List<ImportedBankTransaction> get() = rows.map { it.first }
    }
}

/**
 * Reads a bank's CSV download, whatever the bank: finds the header row (some banks put a summary
 * above it, some have no header at all), works out which column is the date, description, amount
 * (or money out / money in) and balance, how dates are written, and whether money out is shown as
 * negative or positive. The user confirms that guess once per bank layout. Everything happens on the
 * device; a CSV has no account number, so the user says which account it is.
 */
class CsvBankFileReader {

    /**
     * Reads the rows and guesses the layout. With [requireGuess] (the default) a file whose columns the
     * rules can't find is refused; without it, the file is returned with no guess so on-device AI can try.
     */
    fun open(bytes: ByteArray, fileName: String = "the file", requireGuess: Boolean = true): CsvBankFile =
        open(rows(bytes, fileName), fileName, requireGuess)

    /** The file's rows: a CSV's, or the first worksheet's of an Excel (.xlsx) file. */
    fun rows(bytes: ByteArray, fileName: String = "the file"): List<List<String>> {
        if (XlsxReader.isXlsx(bytes)) return XlsxReader().rows(bytes, fileName)
        val text = decode(bytes)
        if (text.contains("<OFX", ignoreCase = true)) {
            throw BankFileException("\"$fileName\" is an OFX file, not a CSV.")
        }
        return parse(text)
    }

    fun open(rows: List<List<String>>, fileName: String, requireGuess: Boolean = true): CsvBankFile {
        if (rows.size < 2) throw BankFileException("\"$fileName\" doesn't look like a bank's download: it has fewer than 2 rows.")
        val headerRow = findHeader(rows)
        val guess = (if (headerRow >= 0) guessFromHeader(rows, headerRow) else null) ?: guessFromValues(rows, headerRow)
        if (guess == null && requireGuess) throw BankFileException(noColumnsMessage(fileName))
        return CsvBankFile(fileName, rows, headerRow, guess)
    }

    // ---- Header and layout ----

    private fun findHeader(rows: List<List<String>>): Int {
        for (i in 0 until minOf(rows.size, 30)) {
            val names = rows[i].map(::norm)
            val known = names.count { n -> ALL_HEADER_WORDS.any { it == n } }
            if (known >= 2 && names.any { it in DATE_HEADERS }) return i
        }
        return unknownHeader(rows)
    }

    /**
     * Headers in words the rules don't know ("Booked On", "Counterparty", a language other than English):
     * a row of text only, as wide as the rows below it, right above the first row that has a date.
     */
    private fun unknownHeader(rows: List<List<String>>): Int {
        val firstWithDate = (0 until minOf(rows.size, 31)).firstOrNull { i ->
            rows[i].any { c -> DateOrder.entries.any { o -> date(c, o) != null } }
        } ?: return -1
        val i = firstWithDate - 1
        if (i < 0) return -1
        val cells = rows[i].filter { it.isNotBlank() }
        val isText = cells.size >= 2 && cells.all { c -> c.any(Char::isLetter) && amount(c) == null }
        return if (isText && rows[i].size >= rows[firstWithDate].size - 1) i else -1
    }

    private fun guessFromHeader(rows: List<List<String>>, headerRow: Int): CsvLayout? {
        val names = rows[headerRow].map(::norm)
        fun find(words: List<String>, exclude: Set<Int> = emptySet()): Int? =
            words.firstNotNullOfOrNull { w -> names.indices.firstOrNull { names[it] == w && it !in exclude } }

        // Both a purchase date and a posted date: the purchase date is "the" date, the posted one is kept too.
        val purchase = find(PURCHASE_DATE_HEADERS)
        val posting = find(POSTED_DATE_HEADERS)
        val date = (if (purchase != null && posting != null) purchase else find(DATE_HEADERS)) ?: return null
        val postDate = posting?.takeIf { it != date }
        val amount = find(AMOUNT_HEADERS)
        val debit = if (amount == null) find(DEBIT_HEADERS) else null
        val credit = if (amount == null) find(CREDIT_HEADERS) else null
        if (amount == null && debit == null && credit == null) return null
        val used = setOfNotNull(date, postDate, amount, debit, credit)
        val description = find(DESCRIPTION_HEADERS, used) ?: return null
        val type = find(TYPE_HEADERS, used + description)
        val data = rows.drop(headerRow + 1)
        val layout = CsvLayout(
            date = date, description = description, postDate = postDate,
            category = find(CATEGORY_HEADERS, used + description + listOfNotNull(type)),
            amount = amount, debit = debit, credit = credit,
            balance = find(BALANCE_HEADERS, used), type = type,
            memo = find(MEMO_HEADERS, used + description + listOfNotNull(type)),
            status = find(STATUS_HEADERS, used), number = find(NUMBER_HEADERS, used),
            payee = find(PAYEE_HEADERS, used + description), purpose = find(PURPOSE_HEADERS, used),
            dateOrder = dateOrder(data.map { it.getOrNull(date).orEmpty() }),
        )
        return layout.copy(moneyOutPositive = amount != null && mostlyPositive(data.mapNotNull { it.getOrNull(amount) }))
    }

    /** No header (some banks): the date column is the one that reads as dates, the amount the first number column, the description the longest text. */
    private fun guessFromValues(rows: List<List<String>>, headerRow: Int): CsvLayout? {
        val data = rows.drop(headerRow + 1).filter { r -> r.any { it.isNotBlank() } }.take(200)
        if (data.isEmpty()) return null
        val columns = data.maxOf { it.size }
        fun share(i: Int, test: (String) -> Boolean): Double =
            data.count { r -> r.getOrNull(i)?.trim()?.let { it.isNotEmpty() && test(it) } == true }.toDouble() / data.size
        val order = (0 until columns).map { i -> dateOrder(data.map { it.getOrNull(i).orEmpty() }) }
        val date = (0 until columns).firstOrNull { i -> share(i) { date(it, order[i]) != null } >= 0.8 } ?: return null
        val amount = (0 until columns).firstOrNull { i -> i != date && share(i) { amount(it) != null && it.any(Char::isDigit) } >= 0.8 }
            ?: return null
        val description = (0 until columns).filter { it != date && it != amount }
            .maxByOrNull { i -> data.sumOf { r -> r.getOrNull(i)?.count(Char::isLetter) ?: 0 } }
            ?.takeIf { i -> data.any { r -> r.getOrNull(i)?.any(Char::isLetter) == true } } ?: return null
        return CsvLayout(
            date = date, description = description, amount = amount, dateOrder = order[date],
            moneyOutPositive = mostlyPositive(data.mapNotNull { it.getOrNull(amount) }),
        )
    }

    /** Most rows of a bank or card file are purchases: if most amounts are positive, money out is shown as positive. */
    private fun mostlyPositive(values: List<String>): Boolean {
        val amounts = values.mapNotNull(::amount).filter { it != 0.0 }
        return amounts.size >= 3 && amounts.count { it > 0 } > amounts.size * 0.6
    }

    // ---- CSV syntax ----

    /** RFC 4180 rows (quoted cells may hold the separator, quotes and line breaks); the separator is guessed. */
    private fun parse(text: String): List<List<String>> {
        val sample = text.lineSequence().filter { it.isNotBlank() }.take(30).toList()
        val separator = listOf(',', ';', '\t', '|').maxByOrNull { sep ->
            val counts = sample.map { line -> countOutsideQuotes(line, sep) }
            if (counts.isEmpty()) 0 else counts.groupingBy { it }.eachCount().filterKeys { it > 0 }.maxOfOrNull { it.value } ?: 0
        } ?: ','
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { cell.append('"'); i++ }
                c == '"' && (quoted || cell.isBlank()) -> { if (!quoted) cell.setLength(0); quoted = !quoted }
                quoted -> cell.append(c)
                c == separator -> { row += cell.toString(); cell.setLength(0) }
                c == '\n' || c == '\r' -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row += cell.toString(); cell.setLength(0)
                    rows += row; row = ArrayList()
                }
                else -> cell.append(c)
            }
            if (rows.size > MAX_ROWS) throw BankFileException("This file is too large to be one bank download.")
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row += cell.toString(); rows += row }
        // A trailing separator on every line leaves an empty last cell: harmless, but drop fully blank rows.
        return rows.filter { r -> r.any { it.isNotBlank() } }
    }

    private fun countOutsideQuotes(line: String, sep: Char): Int {
        var quoted = false
        var n = 0
        for (c in line) {
            if (c == '"') quoted = !quoted else if (c == sep && !quoted) n++
        }
        return n
    }

    private fun decode(bytes: ByteArray): String {
        val strict = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = try {
            strict.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252"))
        }
        return text.removePrefix("﻿")
    }

    companion object {
        private const val MAX_ROWS = 200_000

        internal fun noColumnsMessage(fileName: String) =
            "No date and amount columns were found in \"$fileName\". On your bank's website, download " +
                "account activity as CSV, or as Quicken (.qfx) / OFX (.ofx)."

        internal fun dateOrder(values: List<String>): DateOrder {
            val parts = values.map { it.trim().substringBefore(' ').substringBefore('T') }
                .mapNotNull { NUMERIC_DATE.matchEntire(it)?.groupValues }
            if (parts.isEmpty()) return DateOrder.MDY
            if (parts.any { it[1].length == 4 }) return DateOrder.YMD
            return when {
                parts.any { (it[1].toIntOrNull() ?: 0) > 12 } -> DateOrder.DMY
                else -> DateOrder.MDY
            }
        }

        /** A header for matching: lower case, letters and digits only, single spaces ("Running Bal." -> "running bal"). */
        internal fun norm(s: String): String =
            s.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")

        // Earlier words win: a posting date over a transaction date (as OFX's DTPOSTED), "description" over "details".
        private val DATE_HEADERS = listOf(
            "posting date", "post date", "posted date", "date posted", "transaction date", "trans date",
            "date", "booking date", "value date", "effective date",
        )
        private val PURCHASE_DATE_HEADERS = listOf("transaction date", "trans date", "date")
        private val POSTED_DATE_HEADERS = listOf("posting date", "post date", "posted date", "date posted")
        private val CATEGORY_HEADERS = listOf("category", "transaction category", "merchant category", "match categorize", "categorize")
        private val PAYEE_HEADERS = listOf("from to", "payee name")
        private val PURPOSE_HEADERS = listOf("purpose", "business personal", "business or personal")
        private val DESCRIPTION_HEADERS = listOf(
            "description", "bank description", "transaction description", "payee", "merchant", "merchant name", "name",
            "narrative", "details", "transaction details", "memo",
        )
        private val AMOUNT_HEADERS = listOf("amount", "transaction amount", "amount usd", "amt", "value")
        private val DEBIT_HEADERS = listOf(
            "debit", "debits", "withdrawal", "withdrawals", "money out", "paid out", "debit amount", "amount debit", "charges", "withdrawal amount", "spent",
        )
        private val CREDIT_HEADERS = listOf(
            "credit", "credits", "deposit", "deposits", "money in", "paid in", "credit amount", "amount credit", "deposit amount", "received",
        )
        private val BALANCE_HEADERS = listOf("balance", "running balance", "running bal", "ledger balance", "available balance")
        private val TYPE_HEADERS = listOf("type", "transaction type", "details")
        private val MEMO_HEADERS = listOf("memo", "notes", "extended details")
        private val STATUS_HEADERS = listOf("status", "transaction status")
        private val NUMBER_HEADERS = listOf("card no", "card number", "account number", "account")
        private val ALL_HEADER_WORDS = DATE_HEADERS + DESCRIPTION_HEADERS + AMOUNT_HEADERS + DEBIT_HEADERS + CREDIT_HEADERS +
            BALANCE_HEADERS + TYPE_HEADERS + MEMO_HEADERS + STATUS_HEADERS + CATEGORY_HEADERS + PAYEE_HEADERS + PURPOSE_HEADERS + listOf("check or slip", "check number", "reference")

        /** A category naming one of the user's accounts by its last 4: "Nam CHECKING (8660)". */
        internal val ACCOUNT_CATEGORY = Regex("""\(\s*[A-Za-z]*\s*\d{4}\s*\)\s*$""")

        /** "Business" / "Personal" -> the vault's value; anything else -> null (follows the account). */
        internal fun purpose(value: String): BankAccountUse? = when (value.trim().lowercase()) {
            "business" -> BankAccountUse.BUSINESS
            "personal" -> BankAccountUse.PERSONAL
            else -> null
        }

        private val NUMERIC_DATE = Regex("""(\d{1,4})[-/.](\d{1,2})[-/.](\d{1,4})""")
        private val COMPACT_DATE = Regex("""(\d{4})(\d{2})(\d{2})""")
        private val MONTH_FIRST = Regex("""([A-Za-z]{3,9})\.? (\d{1,2}),? (\d{4})""")
        private val DAY_FIRST = Regex("""(\d{1,2})[ -]([A-Za-z]{3,9})[ -](\d{2,4})""")
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

        /** "11/30/2026", "30/11/26", "2026-11-30", "20261130", "Nov 30, 2026", "30-Nov-2026" -> "2026-11-30"; null when not a date. */
        internal fun date(value: String, order: DateOrder): String? {
            val v = value.trim()
            if (v.isEmpty()) return null
            val token = if (MONTH_FIRST.containsMatchIn(v)) v else v.substringBefore(' ').substringBefore('T')
            val ymd: Triple<Int, Int, Int>? = NUMERIC_DATE.matchEntire(token)?.groupValues?.let { g ->
                val (a, b, c) = Triple(g[1], g[2], g[3])
                when {
                    a.length == 4 -> Triple(a.toInt(), b.toInt(), c.toInt())
                    order == DateOrder.DMY -> Triple(year(c), b.toInt(), a.toInt())
                    else -> Triple(year(c), a.toInt(), b.toInt())
                }
            } ?: COMPACT_DATE.matchEntire(token)?.groupValues?.let { g -> Triple(g[1].toInt(), g[2].toInt(), g[3].toInt()) }
                ?: MONTH_FIRST.find(v)?.groupValues?.let { g -> month(g[1])?.let { m -> Triple(g[3].toInt(), m, g[2].toInt()) } }
                ?: DAY_FIRST.matchEntire(token)?.groupValues?.let { g -> month(g[2])?.let { m -> Triple(year(g[3]), m, g[1].toInt()) } }
            return ymd?.let { (y, m, d) -> runCatching { LocalDate.of(y, m, d).toString() }.getOrNull() }
        }

        private val CURRENCY_MARKS = setOf('$', '€', '£', ' ', ' ', '\'')

        private fun year(s: String): Int = s.toInt().let { if (s.length <= 2) 2000 + it else it }
        private fun month(s: String): Int? = MONTHS.indexOf(s.take(3).lowercase()).takeIf { it >= 0 }?.plus(1)

        /**
         * "$1,234.56", "-5.00", "(5.00)", "$-5.00", "5.00 DR", "1.234,56" (decimal comma) -> signed number;
         * null when the cell isn't a number. Blank -> null.
         */
        internal fun amount(value: String): Double? {
            var v = value.trim().uppercase()
            if (v.isEmpty()) return null
            var negative = false
            if (v.startsWith("(") && v.endsWith(")")) { negative = true; v = v.substring(1, v.length - 1) }
            if (v.endsWith("DR")) { negative = true; v = v.dropLast(2) } else if (v.endsWith("CR")) v = v.dropLast(2)
            v = v.replace("USD", "").filter { it !in CURRENCY_MARKS }
            // Anything else (letters, "/", ":") means it isn't a money amount, e.g. a date.
            if (v.any { !(it.isDigit() || it == '.' || it == ',' || it == '-' || it == '+') }) return null
            if (v.endsWith("-")) { negative = !negative; v = v.dropLast(1) }
            if (v.startsWith("-")) { negative = !negative; v = v.drop(1) } else v = v.removePrefix("+")
            if (v.isEmpty() || !v.any(Char::isDigit) || v.contains('-') || v.contains('+')) return null
            val lastComma = v.lastIndexOf(',')
            val lastDot = v.lastIndexOf('.')
            v = if (lastComma > lastDot && v.length - lastComma - 1 in 1..2) v.replace(".", "").replace(',', '.') else v.replace(",", "")
            val n = v.toDoubleOrNull() ?: return null
            return if (negative) -n else n
        }

        /** The bank's name from the start of the file name ("Chase1234_Activity.CSV" -> "Chase"); null when it is a generic word. */
        internal fun institutionFromFileName(fileName: String): String? {
            val word = fileName.substringAfterLast('/').takeWhile { it.isLetter() }
            return word.takeIf { it.length >= 3 && it.lowercase() !in GENERIC_FILE_WORDS }?.replaceFirstChar { it.uppercase() }
        }

        private val GENERIC_FILE_WORDS = setOf(
            "export", "download", "activity", "statement", "transactions", "transaction", "account", "accounts",
            "csv", "history", "data", "file", "bank", "stmt", "checking", "savings", "credit",
        )
    }
}
