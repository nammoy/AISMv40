package com.app.aisheildme.namtran.tier3_negotiator.router

/**
 * Names of the intents the tests refer to. The definitions live in the seed files
 * (assets/agent_config/agents/); `TestIntentsTest` checks these names match them.
 */
object TestIntents {

    object Healthcare {
        val NEXT_APPOINTMENT = IntentKey(Industry.HEALTHCARE, "NEXT_APPOINTMENT")
        val LIST_APPOINTMENTS = IntentKey(Industry.HEALTHCARE, "LIST_APPOINTMENTS")
        val BOOK_APPOINTMENT = IntentKey(Industry.HEALTHCARE, "BOOK_APPOINTMENT")
        val LIST_MEDICATIONS = IntentKey(Industry.HEALTHCARE, "LIST_MEDICATIONS")
        val LIST_ALLERGIES = IntentKey(Industry.HEALTHCARE, "LIST_ALLERGIES")
        val LIST_DOCTORS = IntentKey(Industry.HEALTHCARE, "LIST_DOCTORS")
    }

    object Banking {
        val SPENDING_SUMMARY = IntentKey(Industry.BANKING, "SPENDING_SUMMARY")
        val ACCOUNT_BALANCE = IntentKey(Industry.BANKING, "ACCOUNT_BALANCE")
        val LIST_SUBSCRIPTIONS = IntentKey(Industry.BANKING, "LIST_SUBSCRIPTIONS")
        val EXPLAIN_CHARGE = IntentKey(Industry.BANKING, "EXPLAIN_CHARGE")
        val DISPUTE_CHARGE = IntentKey(Industry.BANKING, "DISPUTE_CHARGE")
    }

    object Retail {
        val TRACK_ORDER = IntentKey(Industry.RETAIL, "TRACK_ORDER")
        val RECENT_PURCHASES = IntentKey(Industry.RETAIL, "RECENT_PURCHASES")
        val RETURN_WINDOW = IntentKey(Industry.RETAIL, "RETURN_WINDOW")
        val START_RETURN = IntentKey(Industry.RETAIL, "START_RETURN")
    }

    object Insurance {
        val COVERAGE_SUMMARY = IntentKey(Industry.INSURANCE, "COVERAGE_SUMMARY")
        val VISIT_COVERED = IntentKey(Industry.INSURANCE, "VISIT_COVERED")
        val CLAIM_STATUS = IntentKey(Industry.INSURANCE, "CLAIM_STATUS")
        val FILE_CLAIM = IntentKey(Industry.INSURANCE, "FILE_CLAIM")
    }

    /** In seed order. */
    val all: List<IntentKey> = listOf(
        Healthcare.NEXT_APPOINTMENT, Healthcare.LIST_APPOINTMENTS, Healthcare.BOOK_APPOINTMENT,
        Healthcare.LIST_MEDICATIONS, Healthcare.LIST_ALLERGIES, Healthcare.LIST_DOCTORS,
        Banking.SPENDING_SUMMARY, Banking.ACCOUNT_BALANCE, Banking.LIST_SUBSCRIPTIONS,
        Banking.EXPLAIN_CHARGE, Banking.DISPUTE_CHARGE,
        Retail.TRACK_ORDER, Retail.RECENT_PURCHASES, Retail.RETURN_WINDOW, Retail.START_RETURN,
        Insurance.COVERAGE_SUMMARY, Insurance.VISIT_COVERED, Insurance.CLAIM_STATUS, Insurance.FILE_CLAIM,
    )
}

/** True when [route] is what a phrase labeled [expected] should give (null = UNKNOWN). */
fun isCorrect(route: Route, expected: IntentKey?): Boolean =
    if (expected == null) route.isUnknown
    else route.industry == expected.industry && route.intent == expected.name
