package com.app.aisheildme.namtran.tier3_negotiator.router

import android.util.Log
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.app.aisheildme.namtran.MainActivity
import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAi
import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAiStatus
import com.app.aisheildme.namtran.tier3_negotiator.llm.NanoRuntime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the real router (rules + Gemini Nano) on the phone. Needs Gemini Nano downloaded; skipped
 * otherwise. Results go to logcat under [TAG]:
 *
 *   adb logcat -s RouterAccuracy
 *
 * Asserts the Phase 1 bar (90%) on the fixed phrase set, and that Nano does better than the rules
 * alone on the hard phrases.
 */
@RunWith(AndroidJUnit4::class)
class RouterDeviceAccuracyTest {

    private val ai = OnDeviceAi()
    private val rules = RuleRouter()
    private val hybrid = HybridRouter(rules, NanoRouter(NanoRuntime(ai)))

    /**
     * Gemini Nano (AICore) refuses calls from apps that aren't on screen ("ErrorCode 30: Background
     * usage is blocked"), so the app's activity stays open for the whole test.
     */
    @get:Rule
    val activity = ActivityScenarioRule(MainActivity::class.java)

    @Test
    fun hybridRouterOnDevice() = runBlocking {
        val status = ai.status()
        Log.i(TAG, "Gemini Nano status=$status ${ai.diagnostics()}")
        assumeTrue("Gemini Nano is not ready on this device ($status)", status == OnDeviceAiStatus.Ready)

        val fixed = score("fixed phrase set", RouterPhraseSet.phrases)
        val hard = score("hard phrases", RouterHardPhrases.phrases)
        val rulesOnlyHard = RouterHardPhrases.phrases.count { isCorrect(rules.classify(it.text), it.expected) }
        Log.i(TAG, "hard phrases, rules alone: $rulesOnlyHard/${RouterHardPhrases.phrases.size}")

        assertTrue("Fixed set accuracy ${pct(fixed)} is below 90%", fixed >= 0.90)
        assertTrue(
            "Nano did not beat the rules on the hard phrases (${pct(hard)} vs $rulesOnlyHard/${RouterHardPhrases.phrases.size})",
            hard * RouterHardPhrases.phrases.size > rulesOnlyHard,
        )
    }

    private suspend fun score(name: String, phrases: List<LabeledPhrase>): Double {
        var correct = 0
        var nanoUsed = 0
        var nanoMillis = 0L
        for (phrase in phrases) {
            val started = System.nanoTime()
            val route = hybrid.route(phrase.text)
            val millis = (System.nanoTime() - started) / 1_000_000
            val ok = isCorrect(route, phrase.expected)
            if (ok) correct++
            if (route.source == RouteSource.NANO) { nanoUsed++; nanoMillis += millis }
            assertTrue("\"${phrase.text}\" gave an invalid route $route", IntentSchema.isValid(route))
            Log.i(
                TAG,
                "${if (ok) "OK  " else "MISS"} ${route.source} ${millis}ms \"${phrase.text}\" -> ${route.intent}" +
                    " (expected ${phrase.expected?.name ?: "UNKNOWN"})${route.note?.let { " [$it]" } ?: ""}",
            )
        }
        val accuracy = correct.toDouble() / phrases.size
        val avg = if (nanoUsed == 0) 0 else nanoMillis / nanoUsed
        Log.i(TAG, "$name: $correct/${phrases.size} = ${pct(accuracy)}; Nano decided $nanoUsed, avg ${avg}ms")
        return accuracy
    }

    private fun isCorrect(route: Route, expected: IntentSpec?): Boolean =
        if (expected == null) route.isUnknown
        else route.industry == expected.industry && route.intent == expected.name

    private fun pct(x: Double) = "%.1f%%".format(x * 100)

    private companion object {
        const val TAG = "RouterAccuracy"
    }
}
