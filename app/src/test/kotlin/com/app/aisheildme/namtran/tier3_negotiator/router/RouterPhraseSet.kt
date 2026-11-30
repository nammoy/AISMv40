package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Banking
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Healthcare
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Insurance
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Retail

/** One phrase and where it should go; a null [expected] means the router should return UNKNOWN. */
data class LabeledPhrase(val text: String, val expected: IntentSpec?)

/**
 * The fixed phrase set for the Phase 1 exit criterion (routing accuracy of at least 90%). Phrases are
 * written the way people type them: mixed case, typos left out, some without the obvious keyword.
 * Keep the set fixed; add new phrases to a new list rather than editing these, so the accuracy number
 * stays comparable between versions.
 */
object RouterPhraseSet {

    private fun p(text: String, expected: IntentSpec?) = LabeledPhrase(text, expected)

    val phrases: List<LabeledPhrase> = listOf(
        // Healthcare: next appointment
        p("When is my next appointment?", Healthcare.NEXT_APPOINTMENT),
        p("what's my next doctor visit", Healthcare.NEXT_APPOINTMENT),
        p("When do I see Dr. Patel next?", Healthcare.NEXT_APPOINTMENT),
        p("next appt?", Healthcare.NEXT_APPOINTMENT),
        p("Do I have an upcoming appointment", Healthcare.NEXT_APPOINTMENT),
        p("when's my next checkup", Healthcare.NEXT_APPOINTMENT),
        p("What time is my next visit with the dentist?", Healthcare.NEXT_APPOINTMENT),

        // Healthcare: list appointments
        p("Show my appointments this week", Healthcare.LIST_APPOINTMENTS),
        p("list all my doctor appointments", Healthcare.LIST_APPOINTMENTS),
        p("What appointments do I have next month?", Healthcare.LIST_APPOINTMENTS),
        p("any doctor visits scheduled tomorrow", Healthcare.LIST_APPOINTMENTS),
        p("my appointments with Dr Nguyen", Healthcare.LIST_APPOINTMENTS),
        p("What visits did I have last month?", Healthcare.LIST_APPOINTMENTS),

        // Healthcare: book appointment
        p("Book an appointment with Dr. Lee", Healthcare.BOOK_APPOINTMENT),
        p("schedule a checkup for next week", Healthcare.BOOK_APPOINTMENT),
        p("I need to see a doctor", Healthcare.BOOK_APPOINTMENT),
        p("Can you make me a dentist appointment?", Healthcare.BOOK_APPOINTMENT),
        p("reschedule my appointment", Healthcare.BOOK_APPOINTMENT),
        p("set up a visit with my cardiologist", Healthcare.BOOK_APPOINTMENT),

        // Healthcare: medications
        p("What medications am I on?", Healthcare.LIST_MEDICATIONS),
        p("list my meds", Healthcare.LIST_MEDICATIONS),
        p("Which prescriptions do I take?", Healthcare.LIST_MEDICATIONS),
        p("show my current medicine", Healthcare.LIST_MEDICATIONS),
        p("What pills am I taking", Healthcare.LIST_MEDICATIONS),
        p("how much lisinopril do I take", Healthcare.LIST_MEDICATIONS),
        p("my drug list", Healthcare.LIST_MEDICATIONS),

        // Healthcare: allergies
        p("What am I allergic to?", Healthcare.LIST_ALLERGIES),
        p("list my allergies", Healthcare.LIST_ALLERGIES),
        p("Do I have any allergies on file", Healthcare.LIST_ALLERGIES),
        p("am i allergic to penicillin", Healthcare.LIST_ALLERGIES),
        p("show allergy info", Healthcare.LIST_ALLERGIES),

        // Healthcare: doctors
        p("Who is my doctor?", Healthcare.LIST_DOCTORS),
        p("list my doctors", Healthcare.LIST_DOCTORS),
        p("Who's my primary care physician", Healthcare.LIST_DOCTORS),
        p("what is Dr. Patel's phone number", Healthcare.LIST_DOCTORS),
        p("show my care team", Healthcare.LIST_DOCTORS),
        p("Which specialists do I see?", Healthcare.LIST_DOCTORS),

        // Banking: spending
        p("How much did I spend this month?", Banking.SPENDING_SUMMARY),
        p("spending summary for last month", Banking.SPENDING_SUMMARY),
        p("What did I spend on groceries?", Banking.SPENDING_SUMMARY),
        p("show my expenses this week", Banking.SPENDING_SUMMARY),
        p("Where is my money going", Banking.SPENDING_SUMMARY),
        p("break down my spending by category", Banking.SPENDING_SUMMARY),

        // Banking: balance
        p("What's my account balance?", Banking.ACCOUNT_BALANCE),
        p("how much money do I have in checking", Banking.ACCOUNT_BALANCE),
        p("Show my bank balance", Banking.ACCOUNT_BALANCE),
        p("savings account balance", Banking.ACCOUNT_BALANCE),
        p("How much is in my bank account", Banking.ACCOUNT_BALANCE),

        // Banking: subscriptions
        p("What subscriptions am I paying for?", Banking.LIST_SUBSCRIPTIONS),
        p("list my recurring charges", Banking.LIST_SUBSCRIPTIONS),
        p("Which streaming services do I pay for", Banking.LIST_SUBSCRIPTIONS),
        p("show monthly subscriptions", Banking.LIST_SUBSCRIPTIONS),
        p("am I still paying for Netflix", Banking.LIST_SUBSCRIPTIONS),

        // Banking: explain a charge
        p("What is this charge from Amazon?", Banking.EXPLAIN_CHARGE),
        p("explain a transaction on my card", Banking.EXPLAIN_CHARGE),
        p("I don't recognize a charge from yesterday", Banking.EXPLAIN_CHARGE),
        p("what was the $49.99 payment", Banking.EXPLAIN_CHARGE),
        p("Why was I charged twice?", Banking.EXPLAIN_CHARGE),

        // Banking: dispute
        p("Dispute a charge on my credit card", Banking.DISPUTE_CHARGE),
        p("I want to contest this transaction", Banking.DISPUTE_CHARGE),
        p("report a fraudulent charge", Banking.DISPUTE_CHARGE),
        p("get my money back for a double charge", Banking.DISPUTE_CHARGE),
        p("file a dispute with my bank", Banking.DISPUTE_CHARGE),

        // Retail: track order
        p("Where is my order?", Retail.TRACK_ORDER),
        p("track my package", Retail.TRACK_ORDER),
        p("When will my Amazon order arrive", Retail.TRACK_ORDER),
        p("has my delivery shipped yet", Retail.TRACK_ORDER),
        p("order status", Retail.TRACK_ORDER),

        // Retail: recent purchases
        p("What did I buy last week?", Retail.RECENT_PURCHASES),
        p("show my recent purchases", Retail.RECENT_PURCHASES),
        p("list my orders this month", Retail.RECENT_PURCHASES),
        p("find my receipt for the headphones", Retail.RECENT_PURCHASES),
        p("my purchase history", Retail.RECENT_PURCHASES),

        // Retail: return window
        p("Can I still return my shoes?", Retail.RETURN_WINDOW),
        p("when does the return window close", Retail.RETURN_WINDOW),
        p("How long do I have to return the jacket", Retail.RETURN_WINDOW),
        p("is my laptop still returnable", Retail.RETURN_WINDOW),

        // Retail: start a return
        p("Start a return for my order", Retail.START_RETURN),
        p("I want to return these headphones", Retail.START_RETURN),
        p("send back the blender", Retail.START_RETURN),
        p("Request a refund for my purchase", Retail.START_RETURN),
        p("return an item", Retail.START_RETURN),

        // Insurance: coverage
        p("What does my insurance cover?", Insurance.COVERAGE_SUMMARY),
        p("explain my health plan", Insurance.COVERAGE_SUMMARY),
        p("What's my deductible?", Insurance.COVERAGE_SUMMARY),
        p("show my policy details", Insurance.COVERAGE_SUMMARY),
        p("how much is my copay", Insurance.COVERAGE_SUMMARY),

        // Insurance: is a visit covered
        p("Is my dentist visit covered?", Insurance.VISIT_COVERED),
        p("will insurance pay for an MRI", Insurance.VISIT_COVERED),
        p("Does my plan cover physical therapy", Insurance.VISIT_COVERED),
        p("is urgent care covered by my insurance", Insurance.VISIT_COVERED),

        // Insurance: claim status
        p("What's the status of my claim?", Insurance.CLAIM_STATUS),
        p("track my insurance claim", Insurance.CLAIM_STATUS),
        p("Was my claim approved", Insurance.CLAIM_STATUS),
        p("any update on my claims", Insurance.CLAIM_STATUS),

        // Insurance: file a claim
        p("File a claim for my ER visit", Insurance.FILE_CLAIM),
        p("submit an insurance claim", Insurance.FILE_CLAIM),
        p("I need to make a claim for my car accident", Insurance.FILE_CLAIM),
        p("start a new claim", Insurance.FILE_CLAIM),

        // Out of scope: must not be routed anywhere
        p("What's the weather today?", null),
        p("tell me a joke", null),
        p("hello", null),
        p("Play some music", null),
        p("what time is it in Tokyo", null),
    )
}
