package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.config.RealSeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentSchemaTest {

    private val schema = TestSchema.real

    @Test
    fun `the schema lists the seed files' intents in seed order`() {
        assertEquals(TestIntents.all, schema.all.map { it.key })
    }

    @Test
    fun `intent names are unique across industries`() {
        val names = schema.all.map { it.name }
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun `every industry has intents`() {
        Industry.entries.forEach { industry ->
            assertTrue("$industry has no intents", schema.all.any { it.industry == industry })
        }
    }

    @Test
    fun `slots, descriptions and terms come from the catalog`() {
        val spec = schema.find(TestIntents.Healthcare.LIST_APPOINTMENTS)!!
        assertEquals(listOf(Slot.TIME_RANGE, Slot.DOCTOR_NAME), spec.slots.toList())
        assertTrue(spec.description.isNotBlank())
        assertTrue(spec.terms.all.isNotEmpty())
    }

    @Test
    fun `find looks up by industry and name`() {
        assertEquals("LIST_MEDICATIONS", schema.find(Industry.HEALTHCARE, "LIST_MEDICATIONS")?.name)
        assertNull(schema.find(Industry.BANKING, "LIST_MEDICATIONS"))
        assertNull(schema.find(null, "LIST_MEDICATIONS"))
        assertEquals(Industry.BANKING, schema.named("ACCOUNT_BALANCE")?.industry)
        assertNull(schema.named("ORDER_PIZZA"))
    }

    @Test
    fun `unknown route is valid`() {
        assertTrue(schema.isValid(Route.UNKNOWN))
    }

    @Test
    fun `route with an unlisted intent or undeclared slot is invalid`() {
        assertFalse(schema.isValid(Route(Industry.HEALTHCARE, "ORDER_PIZZA", confidence = 0.9f)))
        assertFalse(
            schema.isValid(
                Route(Industry.HEALTHCARE, "LIST_MEDICATIONS", mapOf("time_range" to "today"), confidence = 0.9f),
            ),
        )
        assertFalse(schema.isValid(Route(Industry.HEALTHCARE, "LIST_MEDICATIONS", confidence = 1.5f)))
        assertTrue(
            schema.isValid(
                Route(Industry.HEALTHCARE, "LIST_APPOINTMENTS", mapOf("time_range" to "today"), confidence = 0.8f),
            ),
        )
    }

    @Test
    fun `outward-facing intents are not read-only`() {
        val outward = schema.all.filterNot { it.readOnly }.map { it.name }.toSet()
        assertEquals(setOf("BOOK_APPOINTMENT", "DISPUTE_CHARGE", "START_RETURN", "FILE_CLAIM"), outward)
    }

    @Test
    fun `a switched-off agent's intents can't be routed to`() {
        val withoutBanking = IntentSchema(RealSeed.catalog.disabling(setOf("BANKING")))
        assertTrue(withoutBanking.all.none { it.industry == Industry.BANKING })
        assertFalse(withoutBanking.isValid(Route(Industry.BANKING, "ACCOUNT_BALANCE", confidence = 0.9f)))
        assertEquals(schema.all.count { it.industry != Industry.BANKING }, withoutBanking.all.size)
    }

    @Test
    fun `a switched-off intent can't be routed to`() {
        val catalog = RealSeed.catalog
        val off = catalog.copy(
            agents = catalog.agents.map { agent ->
                agent.copy(intents = agent.intents.map { if (it.name == "LIST_ALLERGIES") it.copy(enabled = false) else it })
            },
        )
        assertNull(IntentSchema(off).named("LIST_ALLERGIES"))
    }

    @Test
    fun `an agent added only in config can be routed to (2_0f)`() {
        val catalog = RealSeed.catalog
        val travel = catalog.agents.first().let { it.copy(code = "TRAVEL", intents = it.intents.map { i -> i.copy(agentCode = "TRAVEL", code = "TRAVEL.${i.name}") }) }
        val withTravel = IntentSchema(catalog.copy(agents = catalog.agents + travel))
        assertEquals(schema.all.size + travel.intents.size, withTravel.all.size)
        assertEquals(Industry("TRAVEL"), withTravel.find(Industry("TRAVEL"), "LIST_DOCTORS")?.industry)
        assertEquals(schema.agents + Industry("TRAVEL"), withTravel.agents)
    }

    @Test
    fun `an empty catalog lists nothing but still accepts UNKNOWN`() {
        assertTrue(IntentSchema.EMPTY.all.isEmpty())
        assertTrue(IntentSchema.EMPTY.isValid(Route.UNKNOWN))
    }
}
