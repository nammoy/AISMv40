package com.app.aisheildme.namtran.tier3_negotiator.agents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class TimeRangesTest {

    /** Tuesday 1 Dec 2026, 12:00 in New York (UTC-5). */
    private val times = TimeRanges(Clock.fixed(Instant.parse("2026-12-01T17:00:00Z"), ZoneId.of("America/New_York")))

    @Test fun ranges_are_local_days_converted_to_vault_utc() {
        val today = times.forSlot("today")!!
        assertEquals("2026-12-01 05:00:00", today.startUtc)
        assertEquals("2026-12-02 05:00:00", today.endUtc)
    }

    @Test fun weeks_start_on_monday() {
        val thisWeek = times.forSlot("this_week")!!
        assertEquals("2026-11-30", thisWeek.start.toLocalDate().toString())
        assertEquals("2026-12-07", thisWeek.end.toLocalDate().toString())
        assertEquals("2026-12-07", times.forSlot("next_week")!!.start.toLocalDate().toString())
        assertEquals("2026-11-23", times.forSlot("last_week")!!.start.toLocalDate().toString())
    }

    @Test fun months() {
        assertEquals("2026-11-01", times.forSlot("last_month")!!.start.toLocalDate().toString())
        assertEquals("2027-01-01", times.forSlot("next_month")!!.start.toLocalDate().toString())
        assertEquals("next month", times.forSlot("next_month")!!.label)
    }

    @Test fun unknown_values_give_no_range() {
        assertNull(times.forSlot(null))
        assertNull(times.forSlot("someday"))
    }

    @Test fun vault_times_are_described_in_local_time() {
        assertEquals("Thu, Dec 3 at 3:30 PM (in 2 days)", times.describe("2026-12-03 20:30:00"))
        assertEquals("Tue, Dec 1 at 8:00 PM (today)", times.describe("2026-12-02 01:00:00"))
        assertEquals("Mon, Nov 30 at 9:00 AM (yesterday)", times.describe("2026-11-30 14:00:00"))
        assertEquals("Tue, Nov 10 at 11:00 AM (21 days ago)", times.describe("2026-11-10 16:00:00"))
    }

    @Test fun end_dates() {
        assertTrue(times.isTodayOrLater(null))
        assertTrue(times.isTodayOrLater("2026-12-01"))
        assertFalse(times.isTodayOrLater("2026-11-30"))
    }
}
