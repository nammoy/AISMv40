package com.app.aisheildme.namtran.tier4_vendor.creditreport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditAccountStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditAccountTypeName
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditBureauName
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InquiryType
import java.time.LocalDate
import java.time.YearMonth

class CreditReportException(message: String) : Exception(message)

/** What a credit report file holds, before the user saves it (step 2.1e). */
data class CreditReportDraft(
    val fileName: String,
    val bureau: CreditBureauName,
    /** ISO date the bureau made the report; today when the file doesn't say. */
    val reportDate: String,
    val reportDateFound: Boolean,
    val scores: List<ReportScore>,
    val accounts: List<ReportAccount>,
    val inquiries: List<ReportInquiry>,
)

/** A score printed in the report, e.g. FICO "8" or FICO "Bankcard 8" (250–900). */
data class ReportScore(val modelName: String, val modelVersion: String?, val value: Long, val min: Long, val max: Long, val date: String)

data class ReportAccount(
    val creditor: String,
    /** As the bureau masks it ("414720XXXXXX"); a number shown in full keeps only its last 4 ("****5558"). */
    val maskedNumber: String?,
    val type: CreditAccountTypeName,
    val status: CreditAccountStatus,
    /** The bureau's own status words ("Open/Never late.", "Paid, Closed/Never late."). */
    val statusText: String? = null,
    val opened: String? = null,
    /** For a closed account: when its status last changed (the report gives no closing date). */
    val closed: String? = null,
    val creditLimit: Double? = null,
    val balance: Double? = null,
    val monthlyPayment: Double? = null,
    val lastReported: String? = null,
)

data class ReportInquiry(val date: String, val requester: String, val type: InquiryType)

/**
 * Reads the text of a credit report as [com.app.aisheildme.namtran.tier4_vendor.pdf.PdfText] gives
 * it. Built against Experian's printable report (annualcreditreport.com / experian.com, Dec 2026):
 * labels without colons, two label–value pairs per line ("Account name JPMCB CARD Balance $629"),
 * a page header and footer on every page, "Open accounts" / "Closed accounts" / "Collection
 * accounts" / "Public records" / "Inquiries" / "Credit scores" sections.
 *
 * Nothing depends on positions: a field is found by its label anywhere on a line, and its value
 * runs to the next label. Equifax and TransUnion use other labels and are not checked against real
 * reports yet; the review screen shows what was read before anything is saved.
 */
object CreditReportReader {

    fun read(text: String, fileName: String, today: LocalDate = LocalDate.now()): CreditReportDraft {
        val lines = text.lines()
            .map { it.replace(' ', ' ').replace("®", "").replace(Regex("""[-•●]"""), " ").replace(Regex("""\s+"""), " ").trim() }
            .filter { it.isNotEmpty() && !isPageNoise(it) }
        if (lines.isEmpty()) throw CreditReportException("The file has no text. A scanned report (a picture of pages) can't be read yet.")

        val bureau = bureauOf(lines, fileName)
        val date = reportDate(lines)
        val reportDate = (date ?: today).toString()
        val accounts = accounts(lines)
        val inquiries = inquiries(lines)
        val scores = scores(lines, reportDate)
        if (accounts.isEmpty() && inquiries.isEmpty() && scores.isEmpty()) {
            throw CreditReportException("No accounts, inquiries or scores were found. Is this a credit report from Experian, Equifax or TransUnion?")
        }
        return CreditReportDraft(fileName, bureau, reportDate, date != null, scores, accounts, inquiries)
    }

    /** The browser's print header and footer on every page. */
    private fun isPageNoise(line: String): Boolean =
        Regex("""^\d{1,2}/\d{1,2}/\d{2,4},? \d{1,2}:\d{2}\s?(AM|PM)\b""", RegexOption.IGNORE_CASE).containsMatchIn(line) ||
            line.startsWith("Prepared For", ignoreCase = true) ||
            Regex("""^https?://\S+(\s+\d+/\d+)?$""").matches(line)

    // ---- Bureau and date ----

    private fun bureauOf(lines: List<String>, fileName: String): CreditBureauName {
        val name = fileName.lowercase()
        listOf(CreditBureauName.EXPERIAN, CreditBureauName.EQUIFAX, CreditBureauName.TRANSUNION)
            .firstOrNull { name.contains(it.name.lowercase()) }?.let { return it }
        val text = lines.joinToString(" ").lowercase()
        val counts = mapOf(
            CreditBureauName.EXPERIAN to Regex("experian").findAll(text).count(),
            CreditBureauName.EQUIFAX to Regex("equifax").findAll(text).count(),
            CreditBureauName.TRANSUNION to Regex("transunion|trans union").findAll(text).count(),
        )
        val best = counts.maxByOrNull { it.value }!!
        return if (best.value > 0) best.key else CreditBureauName.OTHER
    }

    private val REPORT_DATE = Regex(
        """(?i)(?:date generated|report date|date of report|report generated|prepared on|report as of|created on)\s*[:\-]?\s*(.+)""",
    )

    private fun reportDate(lines: List<String>): LocalDate? =
        lines.asSequence().mapNotNull { REPORT_DATE.find(it)?.groupValues?.get(1) }.mapNotNull { firstDate(it) }.firstOrNull()

    // ---- Sections ----

    private enum class Section { OPEN, CLOSED, COLLECTIONS, PUBLIC_RECORDS, INQUIRIES, SCORES, OTHER }

    private val HEADINGS = listOf(
        "open accounts" to Section.OPEN, "closed accounts" to Section.CLOSED,
        "collection accounts" to Section.COLLECTIONS, "collections" to Section.COLLECTIONS,
        "public records" to Section.PUBLIC_RECORDS, "hard inquiries" to Section.INQUIRIES,
        "inquiries" to Section.INQUIRIES, "regular inquiries" to Section.INQUIRIES,
        "credit scores" to Section.SCORES, "personal information" to Section.OTHER,
        "personal statements" to Section.OTHER, "at a glance" to Section.OTHER,
        "accounts" to Section.OPEN, "account history" to Section.OPEN,
    )

    /** A line that is just a section heading. */
    private fun headingOf(line: String): Section? = HEADINGS.firstOrNull { (h, _) -> line.equals(h, ignoreCase = true) }?.second

    /** Each line with the section it sits in. */
    private fun sections(lines: List<String>): List<Pair<Section, String>> {
        var section = Section.OTHER
        return lines.mapNotNull { line ->
            val h = headingOf(line)
            if (h != null) { section = h; null } else section to line
        }
    }

    // ---- Accounts ----

    private enum class Field { NAME, NUMBER, TYPE, OPEN_CLOSED, STATUS, OPENED, CLOSED, BALANCE, LIMIT, PAYMENT, REPORTED, STATUS_UPDATED, OTHER }

    /** Labels the bureaus print. Longest first wins, so "Balance updated" isn't read as "Balance". */
    private val LABELS: List<Pair<String, Field>> = listOf(
        "account name" to Field.NAME, "creditor name" to Field.NAME, "company name" to Field.NAME,
        "account number" to Field.NUMBER, "account #" to Field.NUMBER,
        "account type" to Field.TYPE, "type of account" to Field.TYPE, "loan type" to Field.TYPE,
        "open/closed" to Field.OPEN_CLOSED,
        "status updated" to Field.STATUS_UPDATED,
        "account status" to Field.STATUS, "pay status" to Field.STATUS, "payment status" to Field.STATUS, "status" to Field.STATUS,
        "date opened" to Field.OPENED, "date closed" to Field.CLOSED,
        "balance updated" to Field.REPORTED, "date reported" to Field.REPORTED, "date updated" to Field.REPORTED,
        "highest balance" to Field.OTHER, "high balance" to Field.OTHER, "original balance" to Field.OTHER,
        "current balance" to Field.BALANCE, "balance" to Field.BALANCE,
        "credit limit" to Field.LIMIT,
        "monthly payment" to Field.PAYMENT, "scheduled payment" to Field.PAYMENT,
        "original creditor" to Field.OTHER, "company sold" to Field.OTHER, "credit usage" to Field.OTHER,
        "paid off" to Field.OTHER, "recent payment" to Field.OTHER, "terms" to Field.OTHER,
        "responsibility" to Field.OTHER, "your statement" to Field.OTHER, "past due" to Field.OTHER,
    ).sortedByDescending { it.first.length }

    private data class Hit(val field: Field, val start: Int, val end: Int)

    /** The labels on a line, left to right, without overlaps. */
    private fun hits(line: String): List<Hit> {
        val lower = line.lowercase()
        val taken = BooleanArray(line.length)
        val found = mutableListOf<Hit>()
        for ((label, field) in LABELS) {
            var from = 0
            while (true) {
                val i = lower.indexOf(label, from)
                if (i < 0) break
                from = i + 1
                val end = i + label.length
                val wordStart = i == 0 || lower[i - 1] == ' '
                val wordEnd = end >= lower.length || lower[end] == ' ' || lower[end] == ':' || label.endsWith("#")
                if (!wordStart || !wordEnd || (i until end).any { taken[it] }) continue
                (i until end).forEach { taken[it] = true }
                found += Hit(field, i, end)
            }
        }
        return found.sortedBy { it.start }
    }

    /** Field → value on this line; a value runs to the next label. Only lines that start with a label count. */
    private fun values(line: String): Map<Field, String> {
        val hits = hits(line)
        if (hits.firstOrNull()?.start != 0) return emptyMap()
        return hits.mapIndexed { k, h ->
            val stop = hits.getOrNull(k + 1)?.start ?: line.length
            h.field to line.substring(h.end, stop).trim().trimStart(':').trim()
        }.filter { it.second.isNotEmpty() && it.second != "-" }.toMap()
    }

    private fun accounts(lines: List<String>): List<ReportAccount> {
        val tagged = sections(lines).filter { it.first in setOf(Section.OPEN, Section.CLOSED, Section.COLLECTIONS) }
        // A block starts at each line that opens with an account-name label (Experian), else an account-number label.
        val nameStarts = tagged.indices.filter { values(tagged[it].second).containsKey(Field.NAME) && hits(tagged[it].second).first().field == Field.NAME }
        val starts = nameStarts.ifEmpty { tagged.indices.filter { hits(tagged[it].second).firstOrNull()?.let { h -> h.start == 0 && h.field == Field.NUMBER } == true } }
        val used = HashMap<Pair<String, String?>, Int>()
        return starts.mapIndexedNotNull { k, s ->
            val end = starts.getOrNull(k + 1) ?: tagged.size
            val block = tagged.subList(s, end).map { it.second }.takeWhile { !it.equals("Payment history", true) && !it.equals("Contact info", true) }
            val title = tagged.getOrNull(s - 2)?.second?.takeIf { nameStarts.isNotEmpty() }
            account(block, tagged[s].first, title)?.let { a ->
                val key = a.creditor.lowercase() to a.maskedNumber
                val n = (used[key] ?: 0) + 1
                used[key] = n
                if (n == 1) a else a.copy(creditor = "${a.creditor} ($n)")
            }
        }
    }

    private fun account(block: List<String>, section: Section, title: String?): ReportAccount? {
        val v = HashMap<Field, String>()
        block.forEach { line -> values(line).forEach { (f, value) -> v.putIfAbsent(f, value) } }
        val creditor = v[Field.NAME] ?: title?.substringBeforeLast(" $")?.removeSuffix(" Closed") ?: return null
        val statusText = v[Field.STATUS]
        val openClosed = v[Field.OPEN_CLOSED]?.lowercase()
        val closedFlag = openClosed?.startsWith("closed") == true || section == Section.CLOSED
        return ReportAccount(
            creditor = creditor.trim().take(80),
            maskedNumber = v[Field.NUMBER]?.let(::mask),
            type = typeOf(v[Field.TYPE]?.lowercase().orEmpty(), creditor.lowercase(), section),
            status = statusOf(statusText?.lowercase(), closedFlag, section),
            statusText = statusText?.take(80),
            opened = v[Field.OPENED]?.let { firstDate(it) }?.toString(),
            closed = if (closedFlag) (v[Field.CLOSED] ?: v[Field.STATUS_UPDATED])?.let { firstDate(it) }?.toString() else null,
            creditLimit = v[Field.LIMIT]?.let(::money),
            balance = v[Field.BALANCE]?.let(::money),
            monthlyPayment = v[Field.PAYMENT]?.let(::money),
            lastReported = v[Field.REPORTED]?.let { firstDate(it) }?.toString(),
        )
    }

    /** Keeps the bureau's mask; a number shown in full (no X or *) keeps only its last 4 digits. */
    internal fun mask(value: String): String? {
        val token = value.trim().substringBefore(' ')
        val digits = token.filter(Char::isDigit)
        val masked = token.any { it == 'X' || it == 'x' || it == '*' }
        if (digits.isEmpty()) return if (masked) token.uppercase().take(20) else null
        return if (masked && digits.length <= 6) token.uppercase() else "****" + digits.takeLast(4)
    }

    private fun typeOf(type: String, creditor: String, section: Section): CreditAccountTypeName {
        fun has(vararg words: String) = words.any { it in type }
        return when {
            section == Section.COLLECTIONS || has("collection") -> CreditAccountTypeName.COLLECTION
            has("mortgage", "home equity", "heloc", "real estate") -> CreditAccountTypeName.MORTGAGE
            has("auto", "vehicle") -> CreditAccountTypeName.AUTO_LOAN
            has("student", "education") -> CreditAccountTypeName.STUDENT_LOAN
            has("credit card", "charge card", "revolving", "card", "credit line") -> CreditAccountTypeName.CREDIT_CARD
            has("installment", "personal loan", "unsecured", "loan") -> CreditAccountTypeName.PERSONAL_LOAN
            type.isEmpty() && "card" in creditor -> CreditAccountTypeName.CREDIT_CARD
            else -> CreditAccountTypeName.OTHER
        }
    }

    private fun statusOf(text: String?, closed: Boolean, section: Section): CreditAccountStatus = when {
        section == Section.COLLECTIONS || text?.contains("collection") == true -> CreditAccountStatus.COLLECTION
        text != null && "never late" !in text &&
            listOf("past due", "delinquen", "charge off", "charged off", "late").any { it in text } -> CreditAccountStatus.DELINQUENT
        closed || text?.contains("closed") == true -> CreditAccountStatus.CLOSED
        text != null && listOf("open", "current", "as agreed", "never late").any { it in text } -> CreditAccountStatus.OPEN
        else -> CreditAccountStatus.UNKNOWN
    }

    // ---- Inquiries ----

    private val INQUIRY_DATE = Regex("""(?i)^(?:inquired on|date of inquiry|inquiry date|requested on|date requested)\s*[:\-]?\s*(.+)$""")
    private val INQUIRY_NOISE = listOf("business type", "record until", "continue on", "scheduled to", "address", "phone", "permissible purpose", "comments")

    private fun inquiries(lines: List<String>): List<ReportInquiry> {
        val out = LinkedHashMap<Triple<String, InquiryType, String>, ReportInquiry>()
        var pending: String? = null
        var type = InquiryType.HARD
        for ((section, line) in sections(lines)) {
            if (section != Section.INQUIRIES) { pending = null; continue }
            val lower = line.lowercase()
            if (listOf("soft inquir", "promotional", "account review").any { it in lower } && line.length < 80) { type = InquiryType.SOFT; continue }
            if (INQUIRY_NOISE.any { it in lower } || Regex("""^\(\d{3}\)""").containsMatchIn(line)) continue
            val labelled = INQUIRY_DATE.find(line)
            val date = labelled?.let { firstDate(it.groupValues[1]) }
            when {
                date != null -> pending?.let { name ->
                    val i = ReportInquiry(date.toString(), name.take(80), type)
                    out.putIfAbsent(Triple(i.date, type, name.lowercase()), i)
                    pending = null
                }
                labelled == null && DATE.find(line) != null && !Regex("""\d{5}""").containsMatchIn(line) -> {
                    // A table row: "BANK OF X 02/19/2025".
                    val d = DATE.find(line)!!
                    val name = line.removeRange(d.range).trim().trim('-', ',').trim()
                    val day = parseDate(d.value)
                    if (name.length >= 2 && day != null) out.putIfAbsent(Triple(day.toString(), type, name.lowercase()), ReportInquiry(day.toString(), name.take(80), type))
                }
                // A requester's name: a line with letters and no house number or ZIP code.
                !Regex("""^\d""").containsMatchIn(line) && !Regex("""\b\d{5}\b""").containsMatchIn(line) &&
                    !lower.startsWith("po box") && !lower.startsWith("p.o.") -> pending = line
            }
        }
        return out.values.toList()
    }

    // ---- Scores ----

    private val SCORE_HEADING = Regex("""^(FICO|VantageScore)\s*(.*?)\s*Score\s*([\d.]+)$""", RegexOption.IGNORE_CASE)
    private val SCORE_VALUE = Regex("""^(\d{3})(?:\s+(?![-–]\s*\d)\D.*)?$""")
    private val SCORE_RANGE = Regex("""^(\d{3}) (\d{3})$""")
    private val SCORE_DATE = Regex("""(?i)(?:experian|equifax|transunion) data\s+(.+)$""")

    private fun scores(lines: List<String>, reportDate: String): List<ReportScore> {
        val out = LinkedHashMap<Pair<String, String?>, ReportScore>()
        lines.forEachIndexed { i, line ->
            val h = SCORE_HEADING.matchEntire(line) ?: return@forEachIndexed
            val name = if (h.groupValues[1].equals("fico", true)) "FICO" else "VANTAGESCORE"
            val version = listOf(h.groupValues[2], h.groupValues[3]).filter { it.isNotBlank() }.joinToString(" ")
            var value: Long? = null
            var range: Pair<Long, Long>? = null
            var date: String? = null
            for (j in i + 1 until minOf(lines.size, i + 16)) {
                val l = lines[j]
                if (SCORE_HEADING.matches(l) && j > i + 1 && value != null) break
                if (value == null) SCORE_VALUE.matchEntire(l)?.let { m ->
                    val n = m.groupValues[1].toLong()
                    if (SCORE_RANGE.matches(l)) return@let
                    if (n in 250..900) value = n
                }
                if (range == null) SCORE_RANGE.matchEntire(l)?.let { range = it.groupValues[1].toLong() to it.groupValues[2].toLong() }
                if (date == null) SCORE_DATE.find(l)?.let { date = firstDate(it.groupValues[1])?.toString() }
            }
            // The first page prints "761 Experian data Dec 8, 2026" on the value's line.
            val v = value ?: return@forEachIndexed
            val (min, max) = range ?: (300L to 850L)
            if (v !in min..max) return@forEachIndexed
            out.putIfAbsent(name to version, ReportScore(name, version.ifEmpty { null }, v, min, max, date ?: reportDate))
        }
        return out.values.toList()
    }

    // ---- Dates and amounts ----

    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val MONTH = """(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*\.?"""
    private val DATE = Regex(
        """(?i)\b(?:\d{4}-\d{2}-\d{2}|\d{1,2}/\d{1,2}/\d{4}|\d{1,2}/\d{4}|$MONTH\s+\d{1,2},\s*\d{4}|$MONTH\s+\d{4})\b""",
    )

    private fun firstDate(text: String): LocalDate? = DATE.find(text)?.let { parseDate(it.value) }

    internal fun parseDate(s: String): LocalDate? = runCatching {
        val t = s.trim()
        when {
            Regex("""\d{4}-\d{2}-\d{2}""").matches(t) -> LocalDate.parse(t)
            Regex("""\d{1,2}/\d{1,2}/\d{4}""").matches(t) -> t.split('/').let { (m, d, y) -> LocalDate.of(y.toInt(), m.toInt(), d.toInt()) }
            Regex("""\d{1,2}/\d{4}""").matches(t) -> t.split('/').let { (m, y) -> YearMonth.of(y.toInt(), m.toInt()).atDay(1) }
            else -> {
                val parts = t.replace(",", " ").split(Regex("""\s+""")).filter { it.isNotEmpty() }
                val month = MONTHS.indexOf(parts[0].lowercase().take(3)) + 1
                when {
                    month == 0 -> null
                    parts.size >= 3 -> LocalDate.of(parts[2].toInt(), month, parts[1].toInt())
                    else -> YearMonth.of(parts[1].toInt(), month).atDay(1)
                }
            }
        }
    }.getOrNull()

    private fun money(value: String): Double? {
        val m = Regex("""-?\$\s*\d[\d,]*(?:\.\d{1,2})?|^-?\d[\d,]*(?:\.\d{1,2})?$""").find(value.trim()) ?: return null
        return m.value.replace(Regex("""[$,\s]"""), "").toDoubleOrNull()
    }
}
