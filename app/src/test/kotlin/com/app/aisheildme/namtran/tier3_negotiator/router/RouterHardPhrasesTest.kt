package com.app.aisheildme.namtran.tier3_negotiator.router

import org.junit.Assert.assertTrue
import org.junit.Test

/** Keeps [RouterHardPhrases] honest: every phrase must be one the rules alone are unsure about. */
class RouterHardPhrasesTest {

    private val rules = TestSchema.ruleRouter()

    @Test
    fun `the rules are unsure about every hard phrase`() {
        val confident = RouterHardPhrases.phrases.filter { rules.classify(it.text).confidence >= RuleRouter.CONFIDENT }
        assertTrue(
            "The rules are already confident about: " +
                confident.joinToString { "\"${it.text}\" -> ${rules.classify(it.text).intent}" },
            confident.isEmpty(),
        )
    }
}
