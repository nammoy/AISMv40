package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.config.TermRule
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
            TIME_RANGES.firstOrNull { text.has(it.first) }?.let { put(Slot.TIME_RANGE.key, it.second) }
        }
        if (Slot.DOCTOR_NAME in wanted) {
            DOCTOR_NAME.find(original)?.groupValues?.get(1)?.let { put(Slot.DOCTOR_NAME.key, it) }
        }
    }
}
