package com.app.aisheildme.namtran.tier3_negotiator.llm

import com.app.aisheildme.namtran.tier3_negotiator.router.Industry
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.TestSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonGuardTest {

    private fun ok(output: String): Route {
        val result = JsonGuard.parseRoute(output, TestSchema.real)
        assertTrue("Expected Ok for: $output, got $result", result is JsonGuard.Result.Ok)
        return (result as JsonGuard.Result.Ok).route
    }

    private fun invalid(output: String): String {
        val result = JsonGuard.parseRoute(output, TestSchema.real)
        assertTrue("Expected Invalid for: $output, got $result", result is JsonGuard.Result.Invalid)
        return (result as JsonGuard.Result.Invalid).error
    }

    @Test
    fun `plain JSON becomes a route`() {
        val route = ok("""{"industry":"HEALTHCARE","intent":"NEXT_APPOINTMENT","slots":{"doctor_name":"Patel"},"confidence":0.9}""")
        assertEquals(Industry.HEALTHCARE, route.industry)
        assertEquals("NEXT_APPOINTMENT", route.intent)
        assertEquals(mapOf("doctor_name" to "Patel"), route.slots)
        assertEquals(0.9f, route.confidence, 0.0001f)
    }

    @Test
    fun `JSON inside a code fence with prose around it is found`() {
        val route = ok("Sure! Here you go:\n```json\n{\"industry\":\"BANKING\",\"intent\":\"SPENDING_SUMMARY\",\"slots\":{},\"confidence\":0.8}\n```\nHope that helps.")
        assertEquals("SPENDING_SUMMARY", route.intent)
    }

    @Test
    fun `lowercase industry and intent are accepted`() {
        val route = ok("""{"industry":"retail","intent":"track_order","confidence":0.7}""")
        assertEquals(Industry.RETAIL, route.industry)
        assertEquals("TRACK_ORDER", route.intent)
    }

    @Test
    fun `UNKNOWN becomes the unknown route`() {
        assertEquals(Route.UNKNOWN, ok("""{"industry":null,"intent":"UNKNOWN","slots":{},"confidence":0}"""))
    }

    @Test
    fun `an intent the schema does not list is rejected`() {
        assertTrue(invalid("""{"industry":"BANKING","intent":"TRANSFER_MONEY","confidence":0.9}""").contains("not one of the listed intents"))
        invalid("""{"industry":"TRAVEL","intent":"BOOK_FLIGHT","confidence":0.9}""")
    }

    @Test
    fun `the intent decides the industry, whatever industry the model names`() {
        assertEquals(Industry.HEALTHCARE, ok("""{"industry":"RETAIL","intent":"LIST_MEDICATIONS","confidence":0.9}""").industry)
        assertEquals(Industry.BANKING, ok("""{"intent":"ACCOUNT_BALANCE","confidence":0.9}""").industry)
    }

    @Test
    fun `an industry name copied into the intent is tolerated`() {
        // Seen on a Pixel 10 Pro XL with Gemini Nano: the model copied the industry into the intent.
        assertEquals("ACCOUNT_BALANCE", ok("""{"intent":"BANKING ACCOUNT_BALANCE","confidence":0.8}""").intent)
        assertEquals("BOOK_APPOINTMENT", ok("""{"intent":"HEALTHCARE_BOOK_APPOINTMENT","confidence":0.8}""").intent)
        assertEquals("TRACK_ORDER", ok("""{"intent":"track order","confidence":0.8}""").intent)
        assertEquals("CLAIM_STATUS", ok("""{"intent":"insurance-claim-status","confidence":0.8}""").intent)
    }

    @Test
    fun `a confidence outside 0 to 1 is rejected`() {
        invalid("""{"industry":"HEALTHCARE","intent":"LIST_ALLERGIES","confidence":7}""")
        invalid("""{"industry":"HEALTHCARE","intent":"LIST_ALLERGIES","confidence":"high"}""")
    }

    @Test
    fun `a missing confidence gets the default`() {
        assertEquals(JsonGuard.DEFAULT_CONFIDENCE, ok("""{"industry":"HEALTHCARE","intent":"LIST_ALLERGIES"}""").confidence, 0.0001f)
    }

    @Test
    fun `no JSON object at all is rejected`() {
        invalid("I think the user wants their appointments.")
        invalid("")
        invalid("[1, 2, 3]")
    }

    @Test
    fun `slots the intent does not declare are dropped`() {
        val route = ok("""{"industry":"HEALTHCARE","intent":"LIST_MEDICATIONS","slots":{"doctor_name":"Lee","time_range":"today"},"confidence":0.8}""")
        assertEquals(emptyMap<String, String>(), route.slots)
    }

    @Test
    fun `slot values are checked and normalized`() {
        val route = ok("""{"industry":"HEALTHCARE","intent":"LIST_APPOINTMENTS","slots":{"time_range":"Next Week","doctor_name":"Dr. nguyen"},"confidence":0.8}""")
        assertEquals(mapOf("time_range" to "next_week", "doctor_name" to "Nguyen"), route.slots)

        val bad = ok("""{"industry":"HEALTHCARE","intent":"LIST_APPOINTMENTS","slots":{"time_range":"in 3 days","doctor_name":"<script>"},"confidence":0.8}""")
        assertEquals(emptyMap<String, String>(), bad.slots)
    }

    @Test
    fun `braces inside strings do not confuse the extractor`() {
        val route = ok("""note: {"industry":"INSURANCE","intent":"CLAIM_STATUS","slots":{},"confidence":0.7,"why":"user said } and {"}""")
        assertEquals("CLAIM_STATUS", route.intent)
    }

    @Test
    fun `a broken object before a good one is skipped`() {
        val route = ok("""{"industry": , } then {"industry":"RETAIL","intent":"RECENT_PURCHASES","confidence":0.7}""")
        assertEquals("RECENT_PURCHASES", route.intent)
    }
}
