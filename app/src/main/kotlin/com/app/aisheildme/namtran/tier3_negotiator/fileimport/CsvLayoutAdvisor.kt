package com.app.aisheildme.namtran.tier3_negotiator.fileimport

import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmResult
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmRuntime
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFile
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFileReader
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvLayout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import javax.inject.Inject

/**
 * Asks Gemini Nano which column of a bank's CSV file is which, for a header layout the user hasn't
 * confirmed before. Nano sees only the column names and a few sample rows, and answers with column
 * numbers: it never converts a row, so it can't change an amount or a date. Its answer is then checked
 * against every row of the file ([CsvBankFile.check]) and used only if it reads the file at least as
 * well as the rules' guess. The date order is always worked out from the values, not by the model.
 * Everything runs on the phone; nothing is logged. It never throws: on any problem the rules' guess is used.
 */
class CsvLayoutAdvisor(
    private val llm: LlmRuntime,
    private val timeoutMs: Long,
) {
    @Inject constructor(llm: LlmRuntime) : this(llm, TIMEOUT_MS)

    enum class Source { AI, RULES }

    /** The layout to show on the Columns step (null when neither Nano nor the rules found one), and why. */
    data class Suggestion(val layout: CsvLayout?, val source: Source, val note: String, val millis: Long)

    suspend fun suggest(file: CsvBankFile): Suggestion {
        val rules = file.guessOrNull?.takeIf { file.check(it).usable }
        val fallback = rules ?: file.guessOrNull
        fun useRules(note: String, millis: Long) = Suggestion(fallback, Source.RULES, note, millis)

        var prompt = prompt(file)
        var millis = 0L
        var lastError = ""
        for (attempt in 1..MAX_ATTEMPTS) {
            when (val r = llm.complete(prompt, TEMPERATURE, MAX_OUTPUT_TOKENS, timeoutMs)) {
                is LlmResult.Unavailable -> return useRules("On-device AI isn't ready (${r.status})", millis)
                is LlmResult.TimedOut -> return useRules("On-device AI took too long", millis + r.millis)
                is LlmResult.Error -> return useRules("On-device AI error: ${r.message}", millis)
                is LlmResult.Text -> {
                    millis += r.millis
                    val answers = candidates(r.text, file)
                    if (answers.isEmpty()) {
                        lastError = "not a valid answer"
                        prompt = retryPrompt(file, r.text)
                        continue
                    }
                    // Each reading, checked against every row: most rows read, then best balance agreement.
                    val (ai, aiCheck) = answers
                        .map { a -> fixSign(file, a.copy(dateOrder = file.dateOrderOf(a.date))) }
                        .map { it to file.check(it) }
                        .maxWith(compareBy({ it.second.usable }, { it.second.read }, { it.second.balanceAgreement ?: 0.0 }))
                    if (!aiCheck.usable) return useRules("On-device AI's columns didn't read the file", millis)
                    if (rules != null && file.check(rules).read > aiCheck.read) {
                        return useRules("The usual column names read more rows", millis)
                    }
                    return Suggestion(ai, Source.AI, "Suggested by on-device AI", millis)
                }
            }
        }
        return useRules("On-device AI's answer was rejected: $lastError", millis)
    }

    /** With a balance column, the balances prove whether money out is positive: flip the model's answer if they say so. */
    private fun fixSign(file: CsvBankFile, layout: CsvLayout): CsvLayout {
        if (!layout.oneAmountColumn || layout.balance == null) return layout
        val flipped = layout.copy(moneyOutPositive = !layout.moneyOutPositive)
        val keep = file.check(layout).balanceAgreement ?: return layout
        val flip = file.check(flipped).balanceAgreement ?: return layout
        return if (flip > keep) flipped else layout
    }

    companion object {
        const val MAX_ATTEMPTS = 2

        /** Per call. Generous: the first call of the session loads the model. */
        const val TIMEOUT_MS = 12_000L
        const val TEMPERATURE = 0f
        /** Gemini Nano's limit is 256. A reply of column names is well under it. */
        const val MAX_OUTPUT_TOKENS = 256
        const val SAMPLE_ROWS = 5
        private const val MAX_COLUMNS = 30
        private const val MAX_CELL = 32

        private val json = Json { isLenient = true }

        private val FIELDS = listOf(
            "date", "post_date", "description", "category", "type", "memo",
            "amount", "debit", "credit", "balance", "status", "number",
        )

        /** What a column is called in the prompt: its header, or "Column 3" when the file has none. */
        private fun nameOf(file: CsvBankFile, i: Int): String =
            file.rows.getOrNull(file.headerRow)?.getOrNull(i)?.trim().orEmpty().take(MAX_CELL).ifEmpty { "Column ${i + 1}" }

        /**
         * Which column a field of the reply points at. A small model answers in several ways, all
         * accepted: a column name ("Booked On"), a column number, or the column's sample values copied
         * out ( ["12/03/2026", ...] ), matched back to the column that holds them. Null when it can't be told.
         */
        private fun column(e: JsonElement?, file: CsvBankFile): Int? {
            if (e == null || e is JsonNull) return null
            val columns = minOf(file.columnCount, MAX_COLUMNS)
            val samples = file.samples(SAMPLE_ROWS)
            fun byValues(values: List<String>): Int? {
                val vs = values.map { it.trim() }.filter { it.isNotEmpty() && it != "-" }
                if (vs.isEmpty()) return null
                val hits = (0 until columns).associateWith { i ->
                    vs.count { v -> samples.any { r -> r.getOrNull(i)?.trim().equals(v, ignoreCase = true) || CsvBankFileReader.amount(r.getOrNull(i).orEmpty()).let { a -> a != null && a == CsvBankFileReader.amount(v) } } }
                }
                val best = hits.maxByOrNull { it.value } ?: return null
                return best.key.takeIf { best.value * 2 >= vs.size && hits.count { it.value == best.value } == 1 }
            }
            return when (e) {
                is JsonArray -> byValues(e.mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
                is JsonPrimitive -> {
                    val s = e.contentOrNull?.trim() ?: return null
                    if (!e.isString) return s.toIntOrNull()?.takeIf { it in 0 until columns }
                    val n = CsvBankFileReader.norm(s)
                    (0 until columns).firstOrNull { CsvBankFileReader.norm(nameOf(file, it)) == n }
                        ?: Regex("""(?i)column\s*(\d+)""").matchEntire(s)?.groupValues?.get(1)?.toInt()?.minus(1)?.takeIf { it in 0 until columns }
                        ?: s.toIntOrNull()?.takeIf { it in 0 until columns }
                        ?: byValues(listOf(s))
                }
                else -> null
            }
        }

        /**
         * The model's reply as layouts to try, or empty when it isn't one (no JSON object, or no
         * date/description/amount column). A reply naming both an amount column and money out/in
         * columns (Nano does) gives both readings; [suggest] keeps the one that reads the file best.
         */
        internal fun candidates(reply: String, file: CsvBankFile): List<CsvLayout> {
            val start = reply.indexOf('{')
            val end = reply.lastIndexOf('}')
            if (start < 0 || end <= start) return emptyList()
            val obj = runCatching { json.parseToJsonElement(reply.substring(start, end + 1)) }.getOrNull() as? JsonObject
                ?: return emptyList()
            val c = FIELDS.associateWith { column(obj[it], file) }
            val date = c["date"] ?: return emptyList()
            val description = c["description"] ?: return emptyList()
            val outPositive = (obj["money_out_positive"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() == true
            val base = CsvLayout(
                date = date, description = description, postDate = c["post_date"]?.takeIf { it != date },
                category = c["category"], balance = c["balance"], type = c["type"],
                memo = c["memo"]?.takeIf { it != description }, status = c["status"], number = c["number"],
            )
            val (debit, credit) = c["debit"] to c["credit"]?.takeIf { it != c["debit"] }
            return listOfNotNull(
                if (debit != null || credit != null) base.copy(debit = debit, credit = credit) else null,
                c["amount"]?.let { base.copy(amount = it, moneyOutPositive = outPositive) },
            )
        }

        /** The first reading of the model's reply, or null when it isn't an answer. */
        internal fun parse(reply: String, file: CsvBankFile): CsvLayout? = candidates(reply, file).firstOrNull()

        internal fun prompt(file: CsvBankFile): String = buildString {
            appendLine("A bank or credit card CSV file has these columns (name: sample values):")
            val samples = file.samples(SAMPLE_ROWS)
            for (i in 0 until minOf(file.columnCount, MAX_COLUMNS)) {
                val values = samples.map { r -> r.getOrNull(i)?.trim().orEmpty().take(MAX_CELL).ifEmpty { "-" } }
                appendLine("${nameOf(file, i)}: ${values.joinToString(", ")}")
            }
            appendLine()
            appendLine("For each field below, give the NAME of the column that holds it, or null. Do not copy values.")
            appendLine("date = when it happened; post_date = a second, posted date; description = merchant or payee;")
            appendLine("amount = one column of signed amounts; OR debit = money out and credit = money in, as two columns;")
            appendLine("category = spending category; type = transaction type; memo = notes; balance = running balance;")
            appendLine("status = pending/posted; number = card or account number;")
            appendLine("money_out_positive = true if purchases are positive numbers in the amount column.")
            appendLine()
            appendLine("Reply with this JSON only, column names in quotes:")
            append(FIELDS.joinToString(",", "{", ",\"money_out_positive\":false}") { "\"$it\":\"<column name or null>\"" })
        }

        private fun retryPrompt(file: CsvBankFile, reply: String): String =
            prompt(file) + "\n\nYour last reply could not be used: ${reply.take(120)}\n" +
                "Answer again with column NAMES from the list (e.g. \"${nameOf(file, 0)}\"), not values."
    }
}
