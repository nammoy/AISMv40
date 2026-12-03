package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAiStatus
import com.app.aisheildme.namtran.tier3_negotiator.config.RealSeed
import com.app.aisheildme.namtran.tier3_negotiator.llm.FakeLlm
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NanoRouterTest {

    private val schema = TestSchema.real

    private val good = """{"industry":"HEALTHCARE","intent":"BOOK_APPOINTMENT","slots":{"time_range":"next_week"},"confidence":0.85}"""

    @Test
    fun `a valid first reply is used`() = runTest {
        val llm = FakeLlm(FakeLlm.text(good))
        val outcome = NanoRouter(llm, timeoutMs = 1_000).route("get my tooth looked at next week", schema)

        assertEquals("BOOK_APPOINTMENT", outcome.route?.intent)
        assertEquals(mapOf("time_range" to "next_week"), outcome.route?.slots)
        assertEquals(1, outcome.attempts)
        assertEquals(listOf(0.1f), llm.temperatures)
    }

    @Test
    fun `an invalid reply is retried once with the error`() = runTest {
        val llm = FakeLlm(FakeLlm.text("I think it's an appointment"), FakeLlm.text(good))
        val outcome = NanoRouter(llm, timeoutMs = 1_000).route("get my tooth looked at", schema)

        assertEquals("BOOK_APPOINTMENT", outcome.route?.intent)
        assertEquals(2, outcome.attempts)
        assertTrue(llm.prompts[1].contains("rejected: no JSON object found"))
    }

    @Test
    fun `two invalid replies give no route`() = runTest {
        val llm = FakeLlm(
            FakeLlm.text("""{"industry":"BANKING","intent":"WIRE_MONEY"}"""),
            FakeLlm.text("still not valid"),
        )
        val outcome = NanoRouter(llm, timeoutMs = 1_000).route("send money", schema)

        assertNull(outcome.route)
        assertEquals(2, outcome.attempts)
        assertTrue(outcome.note.contains("rejected twice"))
    }

    @Test
    fun `a timeout gives no route and no retry`() = runTest {
        val llm = FakeLlm(LlmResult.TimedOut(millis = 1_000))
        val outcome = NanoRouter(llm, timeoutMs = 1_000).route("anything", schema)

        assertNull(outcome.route)
        assertEquals(1, llm.prompts.size)
        assertTrue(outcome.note.contains("timed out"))
    }

    @Test
    fun `a model that is not ready gives no route`() = runTest {
        val llm = FakeLlm(LlmResult.Unavailable(OnDeviceAiStatus.Downloadable))
        val outcome = NanoRouter(llm, timeoutMs = 1_000).route("anything", schema)

        assertNull(outcome.route)
        assertEquals(0, outcome.attempts)
        assertTrue(outcome.note.contains("not ready"))
    }

    @Test
    fun `a model error gives no route`() = runTest {
        val outcome = NanoRouter(FakeLlm(LlmResult.Error("boom")), timeoutMs = 1_000).route("anything", schema)
        assertNull(outcome.route)
        assertTrue(outcome.note.contains("boom"))
    }

    @Test
    fun `temperature and output limit come from the catalog's routing prompt`() = runTest {
        val catalog = RealSeed.catalog
        val tuned = catalog.copy(prompts = catalog.prompts.map { if (it.code == "router.classify") it.copy(temperature = 0.3f) else it })
        val llm = FakeLlm(FakeLlm.text(good))
        NanoRouter(llm, timeoutMs = 1_000).route("get my tooth looked at", IntentSchema(tuned))
        assertEquals(listOf(0.3f), llm.temperatures)
    }

    @Test
    fun `without a routing prompt the model is not called`() = runTest {
        val llm = FakeLlm(FakeLlm.text(good))
        val bare = IntentSchema(RealSeed.catalog.copy(prompts = emptyList()))
        val outcome = NanoRouter(llm, timeoutMs = 1_000).route("get my tooth looked at", bare)

        assertNull(outcome.route)
        assertTrue(llm.prompts.isEmpty())
        assertTrue(outcome.note.contains("No routing prompt"))
    }

    @Test
    fun `a routing prompt with the wrong placeholders is not sent`() = runTest {
        val catalog = RealSeed.catalog
        val broken = catalog.copy(prompts = catalog.prompts.map { if (it.code == "router.classify") it.copy(body = it.body + "{{mystery}}") else it })
        val llm = FakeLlm(FakeLlm.text(good))
        val outcome = NanoRouter(llm, timeoutMs = 1_000).route("get my tooth looked at", IntentSchema(broken))

        assertNull(outcome.route)
        assertTrue(llm.prompts.isEmpty())
        assertTrue(outcome.note.contains("broken"))
    }

    @Test
    fun `an intent of a switched-off agent is rejected`() = runTest {
        val withoutHealthcare = IntentSchema(RealSeed.catalog.disabling(setOf("HEALTHCARE")))
        val llm = FakeLlm(FakeLlm.text(good), FakeLlm.text(good))
        val outcome = NanoRouter(llm, timeoutMs = 1_000).route("get my tooth looked at", withoutHealthcare)

        assertNull(outcome.route)
        assertTrue(outcome.note.contains("not one of the listed intents"))
    }
}