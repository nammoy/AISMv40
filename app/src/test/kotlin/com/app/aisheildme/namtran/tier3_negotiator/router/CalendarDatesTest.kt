package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.agents.TimeRanges
import com.app.aisheildme.namtran.tier3_negotiator.llm.JsonGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/** Specific days and months in a question become a time_range the agents' TimeRanges resolve. */
class CalendarDatesTest {

    private fun slot(text: String): String? =
        SlotExtractor.extract(text, Normalized.of(text), setOf(Slot.TIME_RANGE))[Slot.TIME_RANGE.key]

    @Test fun days_in_the_ways_people_write_them() {
        assertEquals("date:11-30", slot("how much do i spent on november 30"))
        assertEquals("date:11-30", slot("What did I spend on Nov 30th?"))
        assertEquals("date:11-30", slot("charges on the 30th of November"))
        assertEquals("date:11-30", slot("spending 30 nov"))
        assertEquals("date:11-30", slot("what did I spend on 11/30"))
        assertEquals("date:2025-11-30", slot("spending on 11/30/2025"))
        assertEquals("date:2025-11-30", slot("spending on 11/30/25"))
        assertEquals("date:2026-11-30", slot("spending on 2026-11-30"))
        assertEquals("date:2025-11-30", slot("spending on November 30, 2025"))
    }

    @Test fun whole_months() {
        assertEquals("month:10", slot("what did I spend in October"))
        assertEquals("month:2025-10", slot("spending October 2025"))
        assertEquals("month:05", slot("how much did I spend in may"))
        assertNull("\"may\" as a verb is not a month", slot("may I see my spending"))
    }

    @Test fun relative_words_still_win_and_nonsense_is_ignored() {
        assertEquals("last_month", slot("what did I spend last month"))
        assertEquals("today", slot("spending today"))
        assertNull(slot("how much did I spend"))
        assertEquals("month:02", slot("spending on February 31")) // no such day: the month is kept
        assertNull(slot("half price 13/45"))
    }

    @Test fun the_rule_router_puts_the_date_on_the_spending_question() {
        val route = TestSchema.ruleRouter().classify("how much do i spent on november 30")
        assertEquals("SPENDING_SUMMARY", route.intent)
        assertEquals(mapOf("time_range" to "date:11-30"), route.slots)
    }

    @Test fun the_model_may_send_the_new_values_too() {
        val ok = JsonGuard.parseRoute("""{"intent":"SPENDING_SUMMARY","slots":{"time_range":"date:2026-11-30"},"confidence":0.9}""", TestSchema.real)
        assertEquals("date:2026-11-30", ((ok as JsonGuard.Result.Ok).route.slots["time_range"]))
        val bad = JsonGuard.parseRoute("""{"intent":"SPENDING_SUMMARY","slots":{"time_range":"date:soon"},"confidence":0.9}""", TestSchema.real)
        assertTrue((bad as JsonGuard.Result.Ok).route.slots.isEmpty())
    }

    // ---- Resolving them (today is Tue 1 Dec 2026 in New York) ----

    private val times = TimeRanges(Clock.fixed(Instant.parse("2026-12-01T17:00:00Z"), ZoneId.of("America/New_York")))

    @Test fun a_day_without_a_year_is_the_nearest_one() {
        val nov30 = times.forSlot("date:11-30")!!
        assertEquals("2026-11-30", nov30.start.toLocalDate().toString())
        assertEquals("2026-12-01", nov30.end.toLocalDate().toString())
        assertEquals("on Nov 30", nov30.label)
        assertEquals("2026-12-24", times.forSlot("date:12-24")!!.start.toLocalDate().toString())
        assertEquals("2027-01-05", times.forSlot("date:01-05")!!.start.toLocalDate().toString())
        assertEquals("on Nov 30, 2025", times.forSlot("date:2025-11-30")!!.label)
    }

    @Test fun a_month_without_a_year_is_the_nearest_one() {
        val october = times.forSlot("month:10")!!
        assertEquals("2026-10-01" to "2026-11-01", october.start.toLocalDate().toString() to october.end.toLocalDate().toString())
        assertEquals("in October", october.label)
        assertEquals("in October 2025", times.forSlot("month:2025-10")!!.label)
        assertNull(times.forSlot("month:13"))
        assertNull(times.forSlot("date:02-30-x"))
    }
}
