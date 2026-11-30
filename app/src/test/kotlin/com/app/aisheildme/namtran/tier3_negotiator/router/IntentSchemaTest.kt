package com.app.aisheildme.namtran.tier3_negotiator.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentSchemaTest {

    @Test
    fun `intent names are unique within an industry`() {
        val keys = IntentSchema.all.map { it.industry to it.name }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `every industry has intents`() {
        Industry.entries.forEach { industry ->
            assertTrue("$industry has no intents", IntentSchema.all.any { it.industry == industry })
        }
    }

    @Test
    fun `find looks up by industry and name`() {
        assertEquals(
            IntentSchema.Healthcare.LIST_MEDICATIONS,
            IntentSchema.find(Industry.HEALTHCARE, "LIST_MEDICATIONS"),
        )
        assertNull(IntentSchema.find(Industry.BANKING, "LIST_MEDICATIONS"))
        assertNull(IntentSchema.find(null, "LIST_MEDICATIONS"))
    }

    @Test
    fun `unknown route is valid`() {
        assertTrue(IntentSchema.isValid(Route.UNKNOWN))
    }

    @Test
    fun `route with an unlisted intent or undeclared slot is invalid`() {
        assertFalse(IntentSchema.isValid(Route(Industry.HEALTHCARE, "ORDER_PIZZA", confidence = 0.9f)))
        assertFalse(
            IntentSchema.isValid(
                Route(Industry.HEALTHCARE, "LIST_MEDICATIONS", mapOf("time_range" to "today"), confidence = 0.9f),
            ),
        )
        assertFalse(IntentSchema.isValid(Route(Industry.HEALTHCARE, "LIST_MEDICATIONS", confidence = 1.5f)))
        assertTrue(
            IntentSchema.isValid(
                Route(Industry.HEALTHCARE, "LIST_APPOINTMENTS", mapOf("time_range" to "today"), confidence = 0.8f),
            ),
        )
    }

    @Test
    fun `outward-facing intents are not read-only`() {
        val outward = IntentSchema.all.filterNot { it.readOnly }.map { it.name }.toSet()
        assertEquals(setOf("BOOK_APPOINTMENT", "DISPUTE_CHARGE", "START_RETURN", "FILE_CLAIM"), outward)
    }
}
