package com.app.aisheildme.namtran.tier3_negotiator.learning

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AmountKind
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RecurringCadence
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.max

/**
 * Finds a payment that comes back on a schedule (docs/AISMv4_FINANCIAL_CLASSIFICATION.md, C.3):
 * monthly, quarterly or yearly, for a fixed or a varying amount. Domain-neutral: it sees only dates
 * and amounts of one series (one payee on one account, one direction), so insurance premiums or
 * prescription refills can use it later. All arithmetic, no model.
 */
object RecurringDetector {

    data class Point(val date: LocalDate, val amount: Double)

    data class Pattern(
        val cadence: RecurringCadence,
        val amountKind: AmountKind,
        /** The middle amount (median), signed like the points. */
        val typical: Double,
        val min: Double,
        val max: Double,
        val occurrences: Int,
        val first: LocalDate,
        val last: LocalDate,
        val nextExpected: LocalDate,
        /** False once the next one is well overdue: it looks stopped or cancelled. */
        val active: Boolean,
    )

    private class Rule(val cadence: RecurringCadence, val gapDays: IntRange, val months: Long, val graceDays: Long)

    private val RULES = listOf(
        Rule(RecurringCadence.MONTHLY, 26..35, 1, 10),
        Rule(RecurringCadence.QUARTERLY, 84..98, 3, 20),
        Rule(RecurringCadence.ANNUAL, 350..380, 12, 30),
    )

    /** Fixed when every amount is within $1 or 1% of the middle one. */
    fun isFixed(amounts: List<Double>, typical: Double): Boolean {
        val tolerance = max(1.0, abs(typical) * 0.01)
        return amounts.all { abs(it - typical) <= tolerance + 1e-9 }
    }

    /**
     * The schedule of [points], or null when they don't come back regularly. Every gap between
     * consecutive points must fit one cadence. Two points are enough only when the amounts nearly
     * agree (within 10%), so two shop visits a month apart aren't taken for a bill; with three or
     * more, the amount may vary up to twice its smallest value (a utility bill).
     */
    fun detect(points: List<Point>, today: LocalDate): Pattern? {
        if (points.size < 2) return null
        val sorted = points.sortedBy { it.date }
        if (sorted.any { it.amount == 0.0 } || sorted.map { it.amount > 0 }.distinct().size != 1) return null
        val gaps = sorted.zipWithNext { a, b -> ChronoUnit.DAYS.between(a.date, b.date) }
        val rule = RULES.firstOrNull { r -> gaps.all { it in r.gapDays.first..r.gapDays.last } } ?: return null

        val sizes = sorted.map { abs(it.amount) }
        val small = sizes.min()
        val big = sizes.max()
        val steadyEnough = if (sorted.size == 2) big <= small * 1.10 + 1e-9 else big <= small * 2.0 + 1e-9
        if (!steadyEnough) return null

        val amounts = sorted.map { it.amount }
        val typical = median(amounts)
        val last = sorted.last().date
        val next = last.plusMonths(rule.months)
        return Pattern(
            cadence = rule.cadence,
            amountKind = if (isFixed(amounts, typical)) AmountKind.FIXED else AmountKind.VARIABLE,
            typical = round2(typical),
            min = amounts.min(),
            max = amounts.max(),
            occurrences = sorted.size,
            first = sorted.first().date,
            last = last,
            nextExpected = next,
            active = !today.isAfter(next.plusDays(rule.graceDays)),
        )
    }

    private fun median(values: List<Double>): Double {
        val s = values.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    private fun round2(v: Double) = Math.round(v * 100) / 100.0
}
