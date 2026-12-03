package com.app.aisheildme.namtran.tier3_negotiator.router

import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 1 exit criterion: the router gets at least 90% of the fixed phrase set right. */
class RouterAccuracyTest {

    private val router = TestSchema.ruleRouter()

    @Test
    fun `rule router meets the 90 percent accuracy bar on the fixed phrase set`() {
        val phrases = RouterPhraseSet.phrases
        val misses = phrases.filterNot { phrase -> isCorrect(router.classify(phrase.text), phrase.expected) }
        val accuracy = (phrases.size - misses.size).toDouble() / phrases.size

        assertTrue(
            "Accuracy ${"%.1f".format(accuracy * 100)}% (${phrases.size - misses.size}/${phrases.size}). Misses:\n" +
                misses.joinToString("\n") { "  \"${it.text}\" -> ${router.classify(it.text).intent}, expected ${it.expected?.name ?: "UNKNOWN"}" },
            accuracy >= REQUIRED,
        )
    }

    @Test
    fun `phrase set has about 100 phrases and covers every intent`() {
        val phrases = RouterPhraseSet.phrases
        assertTrue("Only ${phrases.size} phrases", phrases.size >= 100)
        val covered = phrases.mapNotNull { it.expected }.toSet()
        val missing = TestSchema.real.all.map { it.key }.filterNot { it in covered }
        assertTrue("No phrases for ${missing.map { it.name }}", missing.isEmpty())
        assertTrue("No out-of-scope phrases", phrases.any { it.expected == null })
    }

    @Test
    fun `every route the rule router returns fits the schema`() {
        RouterPhraseSet.phrases.forEach { phrase ->
            val route = router.classify(phrase.text)
            assertTrue("\"${phrase.text}\" gave $route", TestSchema.real.isValid(route))
        }
    }

    /**
     * Step 2.0b exit check: with the rules read from the agent catalog, the rule router still gets
     * every phrase of the fixed set right, as the hard-coded rules did.
     */
    @Test
    fun `rule router from the catalog gets the whole fixed set right`() {
        val misses = RouterPhraseSet.phrases.filterNot { isCorrect(router.classify(it.text), it.expected) }
        assertTrue(misses.joinToString("\n") { "\"${it.text}\" -> ${router.classify(it.text).intent}" }, misses.isEmpty())
    }

    private companion object {
        const val REQUIRED = 0.90
    }
}
