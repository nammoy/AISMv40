package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Banking
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Healthcare
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Insurance
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Retail
import javax.inject.Inject

/**
 * Fast, deterministic first-stage router. Each intent has a [Rule]: groups of terms that must all
 * match, optional boost terms, and terms that rule it out. The best-scoring rule wins.
 *
 * Confidence: one required group matched gives 0.75, two give 0.95, boosts add a little, and a tie
 * between two intents drops it to [AMBIGUOUS]. Below [CONFIDENT], the week 3 Nano router gets a say.
 *
 * Terms are matched on normalized text (lowercase, apostrophes dropped, other punctuation turned
 * into spaces). A term ending in `*` matches any word starting with it; other terms match whole
 * words or whole phrases.
 */
class RuleRouter @Inject constructor() : IntentRouter {

    override suspend fun route(text: String): Route = classify(text)

    /** Same as [route] but not suspending, for tests and the week 3 combined router. */
    fun classify(text: String): Route {
        val normalized = Normalized.of(text)
        if (normalized.words.isEmpty()) return Route.UNKNOWN

        val scored = RULES.mapNotNull { rule -> rule.score(normalized)?.let { rule.intent to it } }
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

        // Shared vocabularies.
        private val APPOINTMENT = terms("appointment*", "appt*", "visit*", "checkup*", "check up")
        private val SEE_DOCTOR = terms("see dr", "see doctor", "see the doctor", "see a doctor", "see the dentist")
        private val DOCTOR = terms(
            "doctor*", "dr", "physician*", "specialist*", "dentist*", "cardiologist*", "dermatologist*",
            "pcp", "care team",
        )
        private val BOOK = terms(
            "book", "schedule", "reschedule", "make", "set up", "arrange", "need to see", "want to see",
        )
        private val DISPUTE = terms(
            "dispute*", "contest*", "fraud*", "chargeback*", "money back", "report a",
        )
        private val TIME = terms(
            "today", "tomorrow", "yesterday", "this week", "next week", "last week", "this month",
            "next month", "last month",
        )
        private val COVERED_SERVICE = terms(
            "visit*", "mri", "therapy", "urgent care", "er", "surgery", "x ray", "xray", "treatment*",
            "procedure*", "test*", "physical", "dentist", "scan*", "shot*", "vaccin*",
        )

        /** Internal so AgentCatalogParityTest can check the seed files match (until step 2.0b). */
        internal val RULES: List<Rule> = listOf(
            // Healthcare
            Rule(
                Healthcare.NEXT_APPOINTMENT,
                all = listOf(
                    APPOINTMENT + SEE_DOCTOR,
                    terms("next", "upcoming", "whens", "when is", "when do", "what time"),
                ),
                none = BOOK + terms("next week", "next month"),
            ),
            Rule(
                Healthcare.LIST_APPOINTMENTS,
                all = listOf(APPOINTMENT),
                any = TIME + terms("show", "list", "all", "scheduled", "have", "did"),
                none = BOOK,
            ),
            Rule(
                Healthcare.BOOK_APPOINTMENT,
                all = listOf(BOOK, APPOINTMENT + SEE_DOCTOR + DOCTOR),
            ),
            Rule(
                Healthcare.LIST_MEDICATIONS,
                all = listOf(
                    terms(
                        "medication*", "meds", "med", "medicine*", "prescri*", "pill*", "drug*",
                        "do i take", "am i taking", "i take",
                    ),
                ),
            ),
            Rule(Healthcare.LIST_ALLERGIES, all = listOf(terms("allerg*"))),
            Rule(
                Healthcare.LIST_DOCTORS,
                all = listOf(
                    DOCTOR,
                    terms("who", "whos", "list", "show", "which", "phone", "number", "address", "contact", "care team"),
                ),
                none = APPOINTMENT + BOOK,
            ),

            // Banking
            Rule(
                Banking.SPENDING_SUMMARY,
                all = listOf(terms("spend*", "spent", "expense*", "money going", "where is my money")),
            ),
            Rule(
                Banking.ACCOUNT_BALANCE,
                all = listOf(terms("balance*", "how much money", "how much is in", "money do i have")),
                any = terms("account*", "bank", "checking", "savings"),
            ),
            Rule(
                Banking.LIST_SUBSCRIPTIONS,
                all = listOf(
                    terms(
                        "subscription*", "recurring", "streaming", "netflix", "spotify", "hulu", "membership*",
                        "paying for", "pay for",
                    ),
                ),
            ),
            Rule(
                Banking.EXPLAIN_CHARGE,
                all = listOf(terms("charge*", "charged", "transaction*", "payment*")),
                any = terms("what", "explain", "why", "recognize", "dont recognize"),
                none = DISPUTE + terms("recurring", "subscription*", "monthly"),
            ),
            Rule(Banking.DISPUTE_CHARGE, all = listOf(DISPUTE)),

            // Retail
            Rule(
                Retail.TRACK_ORDER,
                all = listOf(
                    terms("order", "package*", "parcel*", "delivery", "deliveries", "shipped", "shipment*", "arrive*"),
                    terms("where", "track*", "when", "status", "shipped", "arrive*", "yet", "eta"),
                ),
                none = terms("return*", "refund*"),
            ),
            Rule(
                Retail.RECENT_PURCHASES,
                all = listOf(terms("bought", "buy", "purchase*", "receipt*", "orders", "order history")),
                none = terms("return*", "refund*"),
            ),
            Rule(
                Retail.RETURN_WINDOW,
                all = listOf(
                    terms("return*", "returnable"),
                    terms("still", "window", "how long", "can i", "deadline", "last day", "returnable"),
                ),
            ),
            Rule(Retail.START_RETURN, all = listOf(terms("return*", "send back", "refund*"))),

            // Insurance
            Rule(
                Insurance.COVERAGE_SUMMARY,
                all = listOf(
                    terms(
                        "cover*", "deductible*", "copay*", "co pay", "premium*", "benefit*", "health plan",
                        "policy", "insurance plan", "out of pocket",
                    ),
                ),
            ),
            Rule(
                Insurance.VISIT_COVERED,
                all = listOf(terms("cover*", "pay for", "pays for"), COVERED_SERVICE),
                any = terms("insurance", "plan"),
            ),
            Rule(
                Insurance.CLAIM_STATUS,
                all = listOf(
                    terms("claim*"),
                    terms("status", "track*", "approved", "denied", "update*", "paid", "processed", "was my"),
                ),
            ),
            Rule(
                Insurance.FILE_CLAIM,
                all = listOf(terms("claim*"), terms("file", "submit", "make", "start", "new", "open")),
            ),
        )

        private fun terms(vararg values: String): Set<String> = values.toSet()

        /** One intent's matching rule. */
        internal class Rule(
            val intent: IntentSpec,
            val all: List<Set<String>>,
            val any: Set<String> = emptySet(),
            val none: Set<String> = emptySet(),
        ) {
            /** The rule's score for [text], or null when it doesn't apply. */
            fun score(text: Normalized): Float? {
                if (none.any(text::has)) return null
                if (!all.all { group -> group.any(text::has) }) return null
                val boosts = any.count(text::has)
                return all.size + BOOST * boosts.coerceAtMost(2)
            }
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
