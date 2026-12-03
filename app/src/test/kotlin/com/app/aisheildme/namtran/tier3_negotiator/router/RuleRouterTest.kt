package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.router.TestIntents.Healthcare
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleRouterTest {

    private val router = TestSchema.ruleRouter()

    private fun assertRoutes(text: String, expected: IntentKey) {
        val route = router.classify(text)
        assertEquals("industry for \"$text\"", expected.industry, route.industry)
        assertEquals("intent for \"$text\"", expected.name, route.intent)
    }

    @Test
    fun `blank and unrelated text is unknown with zero confidence`() {
        listOf("", "   ", "?!", "tell me a joke").forEach { text ->
            val route = router.classify(text)
            assertTrue("\"$text\" should be unknown", route.isUnknown)
            assertEquals(0f, route.confidence)
        }
    }

    @Test
    fun `route suspends to the same answer as classify`() = runTest {
        val text = "What medications am I on?"
        assertEquals(router.classify(text), router.route(text))
    }

    @Test
    fun `matching is case and punctuation insensitive`() {
        assertRoutes("WHAT MEDICATIONS AM I ON???", Healthcare.LIST_MEDICATIONS)
        assertRoutes("what’s my next appointment", Healthcare.NEXT_APPOINTMENT)
    }

    @Test
    fun `next appointment wins over the appointment list when next is asked`() {
        assertRoutes("When is my next appointment?", Healthcare.NEXT_APPOINTMENT)
        assertRoutes("Show my appointments", Healthcare.LIST_APPOINTMENTS)
    }

    @Test
    fun `next week and next month are a time range, not the next appointment`() {
        val route = router.classify("What appointments do I have next month?")
        assertEquals(Healthcare.LIST_APPOINTMENTS.name, route.intent)
        assertEquals("next_month", route.slots[Slot.TIME_RANGE.key])
    }

    @Test
    fun `a booking verb turns an appointment question into a booking`() {
        assertRoutes("schedule a checkup for next week", Healthcare.BOOK_APPOINTMENT)
        assertRoutes("book an appointment", Healthcare.BOOK_APPOINTMENT)
    }

    @Test
    fun `doctor name is pulled from Dr and doctor titles`() {
        assertEquals("Patel", router.classify("When do I see Dr. Patel next?").slots[Slot.DOCTOR_NAME.key])
        assertEquals("Lee", router.classify("Book an appointment with Doctor Lee").slots[Slot.DOCTOR_NAME.key])
        assertEquals("Nguyen", router.classify("my appointments with Dr Nguyen").slots[Slot.DOCTOR_NAME.key])
    }

    @Test
    fun `slots an intent does not declare are left out`() {
        val route = router.classify("What medications did Dr. Patel give me this month?")
        assertEquals(Healthcare.LIST_MEDICATIONS.name, route.intent)
        assertTrue(route.slots.isEmpty())
    }

    @Test
    fun `two required groups are more confident than one`() {
        val strong = router.classify("When is my next appointment?")
        val weak = router.classify("list my allergies")
        assertTrue(strong.confidence > weak.confidence)
        assertTrue(weak.confidence >= RuleRouter.CONFIDENT)
        assertTrue(strong.confidence <= 1f)
    }

    @Test
    fun `a tie between two intents is marked as unsure`() {
        // Matches both the allergy rule and the medication rule with one group each.
        val route = router.classify("allergy medicine")
        assertEquals(RuleRouter.AMBIGUOUS, route.confidence)
        assertFalse(route.confidence >= RuleRouter.CONFIDENT)
    }

    @Test
    fun `excluded terms rule an intent out`() {
        assertRoutes("list my recurring charges", TestIntents.Banking.LIST_SUBSCRIPTIONS)
        assertRoutes("Dispute a charge on my credit card", TestIntents.Banking.DISPUTE_CHARGE)
        assertRoutes("Request a refund for my purchase", TestIntents.Retail.START_RETURN)
    }
}
