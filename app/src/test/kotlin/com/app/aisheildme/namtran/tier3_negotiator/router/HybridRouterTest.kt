package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAiStatus
import com.app.aisheildme.namtran.tier3_negotiator.llm.FakeLlm
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridRouterTest {

    private val rules = TestSchema.ruleRouter()

    /** The rules have no idea about this one, so the model gets asked. */
    private val unsure = "Can someone check my tooth soon?"

    private val nanoBooks = """{"industry":"HEALTHCARE","intent":"BOOK_APPOINTMENT","slots":{},"confidence":0.8}"""

    private fun hybrid(llm: FakeLlm) = HybridRouter(rules, NanoRouter(llm, timeoutMs = 1_000), TestSchema.source)

    @Test
    fun `the unsure phrase really is unsure for the rules`() {
        assertTrue(rules.classify(unsure).confidence < RuleRouter.CONFIDENT)
    }

    @Test
    fun `confident rules never call the model`() = runTest {
        val llm = FakeLlm()
        val route = hybrid(llm).route("What medications am I on?")

        assertEquals("LIST_MEDICATIONS", route.intent)
        assertEquals(RouteSource.RULES, route.source)
        assertEquals(0, llm.prompts.size)
    }

    @Test
    fun `unsure rules hand over to Gemini Nano`() = runTest {
        val llm = FakeLlm(FakeLlm.text(nanoBooks))
        val route = hybrid(llm).route(unsure)

        assertEquals("BOOK_APPOINTMENT", route.intent)
        assertEquals(RouteSource.NANO, route.source)
        assertNotNull(route.note)
        assertEquals(1, llm.prompts.size)
    }

    @Test
    fun `when the model is not ready the rules' answer stands`() = runTest {
        val llm = FakeLlm(LlmResult.Unavailable(OnDeviceAiStatus.Unavailable))
        val route = hybrid(llm).route(unsure)

        assertEquals(rules.classify(unsure).intent, route.intent)
        assertEquals(RouteSource.RULES_FALLBACK, route.source)
        assertTrue(route.note!!.contains("not ready"))
    }

    @Test
    fun `when the model times out the rules' answer stands`() = runTest {
        val route = hybrid(FakeLlm(LlmResult.TimedOut(1_000))).route(unsure)
        assertEquals(RouteSource.RULES_FALLBACK, route.source)
    }

    @Test
    fun `routing the same text twice calls the model once`() = runTest {
        val llm = FakeLlm(FakeLlm.text(nanoBooks))
        val router = hybrid(llm)

        val first = router.route(unsure)
        val second = router.route("  can someone check my TOOTH soon?  ")

        assertEquals(first, second)
        assertEquals(1, llm.prompts.size)
    }

    @Test
    fun `a failed model call is not cached`() = runTest {
        val llm = FakeLlm(LlmResult.Unavailable(OnDeviceAiStatus.Downloading))
        val router = hybrid(llm)
        assertEquals(RouteSource.RULES_FALLBACK, router.route(unsure).source)

        llm.enqueue(FakeLlm.text(nanoBooks))
        assertEquals(RouteSource.NANO, router.route(unsure).source)
        assertEquals(2, llm.prompts.size)
    }

    @Test
    fun `whatever the model says, the result fits the schema`() = runTest {
        val replies = listOf(
            nanoBooks,
            """{"industry":null,"intent":"UNKNOWN","slots":{},"confidence":0}""",
            "garbage",
            """{"industry":"BANKING","intent":"HACK","confidence":2}""",
        )
        replies.forEach { reply ->
            val route = hybrid(FakeLlm(FakeLlm.text(reply), FakeLlm.text(reply))).route(unsure)
            assertTrue("$reply gave $route", TestSchema.real.isValid(route))
        }
    }

    @Test
    fun `a reloaded catalog drops the cached model answers`() = runTest {
        var schema = TestSchema.real
        val llm = FakeLlm(FakeLlm.text(nanoBooks), FakeLlm.text(nanoBooks))
        val router = HybridRouter(rules, NanoRouter(llm, timeoutMs = 1_000)) { schema }

        router.route(unsure)
        schema = IntentSchema(TestSchema.real.catalog)
        router.route(unsure)
        assertEquals(2, llm.prompts.size)
    }

    @Test
    fun `an answer for an intent that was switched off is not served from the cache`() = runTest {
        var schema = TestSchema.real
        val llm = FakeLlm(FakeLlm.text(nanoBooks), FakeLlm.text(nanoBooks), FakeLlm.text(nanoBooks))
        val router = HybridRouter(rules, NanoRouter(llm, timeoutMs = 1_000)) { schema }
        assertEquals("BOOK_APPOINTMENT", router.route(unsure).intent)

        schema = IntentSchema(TestSchema.real.catalog.disabling(setOf("HEALTHCARE")))
        val route = router.route(unsure)
        assertTrue("$route", schema.isValid(route))
        assertTrue(route.industry != Industry.HEALTHCARE)
    }
}