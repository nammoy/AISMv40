package com.app.aisheildme.namtran.tier3_negotiator.learning

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AmountKind
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RecurringCadence
import com.app.aisheildme.namtran.tier3_negotiator.learning.RecurringDetector.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Recurring payments from made-up dates and amounts. */
class RecurringDetectorTest {

    private val today = LocalDate.parse("2026-12-10")
    private fun series(vararg p: Pair<String, Double>) = p.map { Point(LocalDate.parse(it.first), it.second) }
    private fun detect(vararg p: Pair<String, Double>) = RecurringDetector.detect(series(*p), today)

    @Test fun a_monthly_subscription_is_fixed_with_its_next_date() {
        val p = detect("2026-08-05" to -15.99, "2026-09-05" to -15.99, "2026-10-06" to -15.99, "2026-11-05" to -15.99)!!
        assertEquals(RecurringCadence.MONTHLY to AmountKind.FIXED, p.cadence to p.amountKind)
        assertEquals(-15.99, p.typical, 0.0)
        assertEquals(4, p.occurrences)
        assertEquals(LocalDate.parse("2026-12-05"), p.nextExpected)
        assertTrue(p.active)
    }

    @Test fun a_utility_bill_is_monthly_and_variable_with_its_range() {
        val p = detect("2026-11-03" to -120.00, "2026-09-02" to -80.00, "2026-10-04" to -95.50)!!
        assertEquals(RecurringCadence.MONTHLY to AmountKind.VARIABLE, p.cadence to p.amountKind)
        assertEquals(-95.50, p.typical, 0.0)
        assertEquals(-120.00 to -80.00, p.min to p.max)
        assertEquals(LocalDate.parse("2026-09-02"), p.first)
    }

    @Test fun quarterly_and_annual() {
        val q = detect("2026-03-15" to -300.0, "2026-06-14" to -300.0, "2026-09-15" to -300.0)!!
        assertEquals(RecurringCadence.QUARTERLY, q.cadence)
        assertEquals(LocalDate.parse("2026-12-15"), q.nextExpected)

        val a = detect("2024-12-01" to -99.0, "2025-12-02" to -99.0)!!
        assertEquals(RecurringCadence.ANNUAL to AmountKind.FIXED, a.cadence to a.amountKind)
        assertEquals("Due 2026-12-02, still within its grace days", true, a.active)
    }

    @Test fun pay_coming_in_monthly_counts_too() {
        val p = detect("2026-10-01" to 2500.0, "2026-11-01" to 2500.0, "2026-12-01" to 2700.00)!!
        assertEquals(RecurringCadence.MONTHLY, p.cadence)
        assertEquals(AmountKind.VARIABLE, p.amountKind)
        assertEquals(2500.0, p.typical, 0.0)
    }

    @Test fun irregular_spending_is_not_recurring() {
        assertNull("Two shop visits a month apart, different amounts", detect("2026-10-03" to -82.10, "2026-11-02" to -40.00))
        assertNull("Weekly", detect("2026-11-01" to -10.0, "2026-11-08" to -10.0, "2026-11-15" to -10.0))
        assertNull("Gaps that don't agree", detect("2026-09-01" to -10.0, "2026-10-01" to -10.0, "2026-12-20" to -10.0))
        assertNull("Varies too much", detect("2026-09-01" to -10.0, "2026-10-01" to -50.0, "2026-11-01" to -12.0))
        assertNull("Once is not a pattern", detect("2026-11-01" to -10.0))
    }

    @Test fun one_that_stopped_is_not_active() {
        val p = detect("2026-06-01" to -9.99, "2026-07-01" to -9.99, "2026-08-01" to -9.99)!!
        assertFalse(p.active)
    }

    @Test fun fixed_allows_a_dollar_or_one_percent() {
        assertTrue(RecurringDetector.isFixed(listOf(-1000.0, -1009.0), -1000.0))
        assertTrue(RecurringDetector.isFixed(listOf(-20.0, -20.90), -20.0))
        assertFalse(RecurringDetector.isFixed(listOf(-20.0, -21.50), -20.0))
    }
}
