package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.config.TermRule
import java.time.LocalDate
import javax.inject.Inject

/**
 * Fast, deterministic first-stage router. Each intent in the [IntentSchema] has matching terms
 * (from the agent catalog's `TERM_*` rows): groups of terms that must all match, optional boost
 * terms, and terms that rule it out. The best-scoring intent wins.
 *
 * Confidence: one required group matched gives 0.75, two give 0.95, boosts add a little, and a tie
 * between two intents drops it to [AMBIGUOUS]. Below [CONFIDENT], the Nano router gets a say.
 *
 * Terms are matched on normalized text (lowercase, apostrophes dropped, other punctuation turned
 * into spaces). A term ending in `*` matches any word starting with it; other terms match whole
 * words or whole phrases. The terms are configuration; this scoring is code.
 */
class RuleRouter @Inject constructor(private val schemas: IntentSchemaSource) : IntentRouter {

    override suspend fun route(text: String): Route = classify(text, schemas.current())

    /** Same as [route] against a given schema, not suspending (the hybrid router passes its snapshot). */
    fun classify(text: String, schema: IntentSchema): Route {
        val normalized = Normalized.of(text)
        if (normalized.words.isEmpty()) return Route.UNKNOWN

        val scored = schema.all.mapNotNull { spec -> score(spec.terms, normalized)?.let { spec to it } }
            .sortedByDescending { it.second }
        val best = scored.firstOrNull() ?: return Route.UNKNOWN
        val runnerUp = scored.getOrNull(1)

        val confidence = if (runnerUp != null && runnerUp.second >= best.second) {
            AMBIGUOUS
        } else {
            (BASE + STEP * best.second).coerceAtMost(MAX)
        }
        val spec = best.first
        return Route(
            industry = spec.industry,
            intent = spec.name,
            slots = SlotExtractor.extract(text, normalized, spec.slots),
            confidence = confidence,
        )
    }

    companion object {
        /** At or above this, the rule router's answer is used without asking the model. */
        const val CONFIDENT = 0.7f
        const val AMBIGUOUS = 0.5f
        private const val BASE = 0.55f
        private const val STEP = 0.2f
        private const val MAX = 0.95f
        private const val BOOST = 0.25f

        /** An intent's score for [text], or null when its terms don't apply. */
        private fun score(terms: TermRule, text: Normalized): Float? {
            if (terms.all.isEmpty()) return null
            if (terms.none.any(text::has)) return null
            if (!terms.all.all { group -> group.any(text::has) }) return null
            val boosts = terms.any.count(text::has)
            return terms.all.size + BOOST * boosts.coerceAtMost(2)
        }
    }
}

/** Text prepared for term matching. */
internal class Normalized private constructor(val words: List<String>) {
    private val padded = words.joinToString(" ", prefix = " ", postfix = " ")

    /** True if [term] matches: a `*` suffix is a word prefix, anything else a whole word or phrase. */
    fun has(term: String): Boolean =
        if (term.endsWith("*")) {
            val prefix = term.dropLast(1)
            if (' ' in prefix) padded.contains(" $prefix") else words.any { it.startsWith(prefix) }
        } else {
            padded.contains(" $term ")
        }

    companion object {
        private val APOSTROPHES = Regex("['’]")
        private val NON_WORD = Regex("[^a-z0-9]+")

        fun of(text: String): Normalized {
            val cleaned = text.lowercase().replace(APOSTROPHES, "").replace(NON_WORD, " ").trim()
            return Normalized(if (cleaned.isEmpty()) emptyList() else cleaned.split(' '))
        }
    }
}

/** Pulls the slots an intent declares out of the user's text. */
internal object SlotExtractor {

    private val TIME_RANGES = listOf(
        "today" to "today",
        "tomorrow" to "tomorrow",
        "yesterday" to "yesterday",
        "this week" to "this_week",
        "next week" to "next_week",
        "last week" to "last_week",
        "this month" to "this_month",
        "next month" to "next_month",
        "last month" to "last_month",
    )

    /** "Dr. Patel", "Dr Nguyen", "doctor Lee": a title followed by a capitalized name. */
    private val DOCTOR_NAME = Regex("""\b(?:[Dd]r\.?|[Dd]octor)\s+([A-Z][A-Za-z-]+)""")

    fun extract(original: String, text: Normalized, wanted: Set<Slot>): Map<String, String> = buildMap {
        if (Slot.TIME_RANGE in wanted) {
            (TIME_RANGES.firstOrNull { text.has(it.first) }?.second ?: CalendarDates.find(original, text))
                ?.let { put(Slot.TIME_RANGE.key, it) }
        }
        if (Slot.DOCTOR_NAME in wanted) {
            DOCTOR_NAME.find(original)?.groupValues?.get(1)?.let { put(Slot.DOCTOR_NAME.key, it) }
        }
        if (Slot.PURPOSE in wanted) purpose(text)?.let { put(Slot.PURPOSE.key, it) }
    }

    /** "business and personal" / "all accounts" -> all; "business", "LLC" -> business; "personal" -> personal. */
    fun purpose(text: Normalized): String? = when {
        ALL_PURPOSES.any(text::has) -> "all"
        BUSINESS_WORDS.any(text::has) -> "business"
        PERSONAL_WORDS.any(text::has) -> "personal"
        else -> null
    }

    private val ALL_PURPOSES = listOf(
        "business and personal", "personal and business", "all accounts", "all my accounts", "all of my accounts",
        "including business", "including my business", "with business",
    )
    private val BUSINESS_WORDS = listOf("business*", "llc")
    private val PERSONAL_WORDS = listOf("personal", "personally")
}

/**
 * A specific day or month in the user's words, as a time_range value that TimeRanges resolves:
 * "date:2026-11-30", or "date:11-30" when no year is given (the nearest Nov 30, before or after
 * today); "month:2025-10", or "month:10" (the nearest October). Understood: "November 30",
 * "Nov 30th", "30th of November", "11/30", "11/30/2026", "2026-11-30", "in November",
 * "October 2025". "May" on its own is a month only after in / for / during / of / since.
 */
internal object CalendarDates {

    private val MONTHS = mapOf(
        "january" to 1, "jan" to 1, "february" to 2, "feb" to 2, "march" to 3, "mar" to 3,
        "april" to 4, "apr" to 4, "may" to 5, "june" to 6, "jun" to 6, "july" to 7, "jul" to 7,
        "august" to 8, "aug" to 8, "september" to 9, "sept" to 9, "sep" to 9, "october" to 10, "oct" to 10,
        "november" to 11, "nov" to 11, "december" to 12, "dec" to 12,
    )
    private val ISO = Regex("""\b(\d{4})-(\d{1,2})-(\d{1,2})\b""")
    private val US = Regex("""(?<![\d/])(\d{1,2})/(\d{1,2})(?:/(\d{4}|\d{2}))?(?![\d/])""")
    private val DAY = Regex("""(\d{1,2})(?:st|nd|rd|th)?""")
    private val YEAR = Regex("""(?:19|20)\d{2}""")
    private val MONTH_LEAD_INS = setOf("in", "for", "during", "of", "since")

    fun find(original: String, text: Normalized): String? {
        ISO.find(original)?.let { m ->
            date(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())?.let { return it }
        }
        US.find(original)?.let { m ->
            val y = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { if (it.length == 2) 2000 + it.toInt() else it.toInt() }
            date(y, m.groupValues[1].toInt(), m.groupValues[2].toInt())?.let { return it }
        }
        val words = text.words
        for ((i, word) in words.withIndex()) {
            val month = MONTHS[word] ?: continue
            val next = words.getOrNull(i + 1)
            val prev = words.getOrNull(i - 1)
            fun year(w: String?) = w?.takeIf { YEAR.matches(it) }?.toInt()
            // "November 30", "Nov 30th 2025"
            next?.let { DAY.matchEntire(it) }?.let { d ->
                date(year(words.getOrNull(i + 2)), month, d.groupValues[1].toInt())?.let { return it }
            }
            // "30th of November", "30 November"
            (if (prev == "of") words.getOrNull(i - 2) else prev)?.let { DAY.matchEntire(it) }?.let { d ->
                date(year(next), month, d.groupValues[1].toInt())?.let { return it }
            }
            // "in November", "October 2025"
            if (word == "may" && prev !in MONTH_LEAD_INS) continue
            val y = year(next)
            return if (y != null) "month:%04d-%02d".format(y, month) else "month:%02d".format(month)
        }
        return null
    }

    private fun date(year: Int?, month: Int, day: Int): String? {
        if (month !in 1..12 || day !in 1..31) return null
        // No year: the day must exist in some year (a leap year allows Feb 29).
        if (year == null) return runCatching { LocalDate.of(2024, month, day) }.getOrNull()?.let { "date:%02d-%02d".format(month, day) }
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()?.let { "date:$it" }
    }
}