package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Banking
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Healthcare
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Insurance
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema.Retail

/**
 * Phrases the rule router is NOT confident about (checked by RouterHardPhrasesTest), written in
 * everyday words with none of the rules' keywords. They measure what Gemini Nano adds on top of the
 * rules. Separate from [RouterPhraseSet] so that set's accuracy number stays comparable.
 */
object RouterHardPhrases {

    private fun p(text: String, expected: IntentSpec?) = LabeledPhrase(text, expected)

    val phrases: List<LabeledPhrase> = listOf(
        p("I need my tooth looked at, can you get me in somewhere next week?", Healthcare.BOOK_APPOINTMENT),
        p("Can someone check my tooth soon?", Healthcare.BOOK_APPOINTMENT),
        p("Who's my heart guy and how do I reach him?", Healthcare.LIST_DOCTORS),
        p("How much cash do I have right now?", Banking.ACCOUNT_BALANCE),
        p("Where did all my paycheck go this month?", Banking.SPENDING_SUMMARY),
        p("My stuff from Amazon hasn't shown up", Retail.TRACK_ORDER),
        p("Can the jacket still go back to the store?", Retail.RETURN_WINDOW),
        p("Did the insurance company ever pay my ER bill?", Insurance.CLAIM_STATUS),
        p("What's the weather tomorrow?", null),
        p("Tell me a joke", null),
        p("Order a pizza", null),
    )
}
