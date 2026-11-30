package com.app.aisheildme.namtran.tier3_negotiator.router

/** A value the router can pull out of the user's text and pass to the agent. */
enum class Slot(val key: String) {
    /** A relative time range: today, tomorrow, this_week, next_week, this_month, last_month. */
    TIME_RANGE("time_range"),

    /** A doctor's surname, from "Dr. Patel" or "doctor Patel". */
    DOCTOR_NAME("doctor_name"),
}

/**
 * One thing the user can ask for. [readOnly] intents are answered from the vault; the others lead to
 * an outward-facing workflow that needs the user's approval (Phase 2 and later).
 */
data class IntentSpec(
    val industry: Industry,
    val name: String,
    val slots: Set<Slot> = emptySet(),
    val readOnly: Boolean = true,
)

/**
 * The fixed set of intents Tier 3 knows about. Both routers (rules now, Gemini Nano in week 3) may
 * only return an intent listed here, or [Route.UNKNOWN]. The Nano router's JSON output is checked
 * against this schema.
 */
object IntentSchema {

    object Healthcare {
        val NEXT_APPOINTMENT = IntentSpec(Industry.HEALTHCARE, "NEXT_APPOINTMENT", setOf(Slot.DOCTOR_NAME))
        val LIST_APPOINTMENTS = IntentSpec(Industry.HEALTHCARE, "LIST_APPOINTMENTS", setOf(Slot.TIME_RANGE, Slot.DOCTOR_NAME))
        val BOOK_APPOINTMENT = IntentSpec(Industry.HEALTHCARE, "BOOK_APPOINTMENT", setOf(Slot.TIME_RANGE, Slot.DOCTOR_NAME), readOnly = false)
        val LIST_MEDICATIONS = IntentSpec(Industry.HEALTHCARE, "LIST_MEDICATIONS")
        val LIST_ALLERGIES = IntentSpec(Industry.HEALTHCARE, "LIST_ALLERGIES")
        val LIST_DOCTORS = IntentSpec(Industry.HEALTHCARE, "LIST_DOCTORS", setOf(Slot.DOCTOR_NAME))
    }

    object Banking {
        val SPENDING_SUMMARY = IntentSpec(Industry.BANKING, "SPENDING_SUMMARY", setOf(Slot.TIME_RANGE))
        val ACCOUNT_BALANCE = IntentSpec(Industry.BANKING, "ACCOUNT_BALANCE")
        val LIST_SUBSCRIPTIONS = IntentSpec(Industry.BANKING, "LIST_SUBSCRIPTIONS")
        val EXPLAIN_CHARGE = IntentSpec(Industry.BANKING, "EXPLAIN_CHARGE", setOf(Slot.TIME_RANGE))
        val DISPUTE_CHARGE = IntentSpec(Industry.BANKING, "DISPUTE_CHARGE", setOf(Slot.TIME_RANGE), readOnly = false)
    }

    object Retail {
        val TRACK_ORDER = IntentSpec(Industry.RETAIL, "TRACK_ORDER")
        val RECENT_PURCHASES = IntentSpec(Industry.RETAIL, "RECENT_PURCHASES", setOf(Slot.TIME_RANGE))
        val RETURN_WINDOW = IntentSpec(Industry.RETAIL, "RETURN_WINDOW")
        val START_RETURN = IntentSpec(Industry.RETAIL, "START_RETURN", readOnly = false)
    }

    object Insurance {
        val COVERAGE_SUMMARY = IntentSpec(Industry.INSURANCE, "COVERAGE_SUMMARY")
        val VISIT_COVERED = IntentSpec(Industry.INSURANCE, "VISIT_COVERED")
        val CLAIM_STATUS = IntentSpec(Industry.INSURANCE, "CLAIM_STATUS")
        val FILE_CLAIM = IntentSpec(Industry.INSURANCE, "FILE_CLAIM", readOnly = false)
    }

    val all: List<IntentSpec> = listOf(
        Healthcare.NEXT_APPOINTMENT, Healthcare.LIST_APPOINTMENTS, Healthcare.BOOK_APPOINTMENT,
        Healthcare.LIST_MEDICATIONS, Healthcare.LIST_ALLERGIES, Healthcare.LIST_DOCTORS,
        Banking.SPENDING_SUMMARY, Banking.ACCOUNT_BALANCE, Banking.LIST_SUBSCRIPTIONS,
        Banking.EXPLAIN_CHARGE, Banking.DISPUTE_CHARGE,
        Retail.TRACK_ORDER, Retail.RECENT_PURCHASES, Retail.RETURN_WINDOW, Retail.START_RETURN,
        Insurance.COVERAGE_SUMMARY, Insurance.VISIT_COVERED, Insurance.CLAIM_STATUS, Insurance.FILE_CLAIM,
    )

    private val byKey: Map<Pair<Industry, String>, IntentSpec> = all.associateBy { it.industry to it.name }

    /** The intent with this industry and name, or null if the schema has none. */
    fun find(industry: Industry?, name: String): IntentSpec? = industry?.let { byKey[it to name] }

    /**
     * True when [route] is allowed by the schema: either [Route.UNKNOWN], or a listed intent whose
     * slots are all ones that intent declares.
     */
    fun isValid(route: Route): Boolean {
        if (route.isUnknown) return route.industry == null && route.intent == Route.UNKNOWN_INTENT
        val spec = find(route.industry, route.intent) ?: return false
        val allowed = spec.slots.map { it.key }.toSet()
        return route.confidence in 0f..1f && route.slots.keys.all { it in allowed }
    }
}
