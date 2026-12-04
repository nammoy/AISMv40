package com.app.aisheildme.namtran.tier3_negotiator.agents

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultTime
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs

/** A half-open local time range [start, end) with a phrase for answers ("next week"). */
data class TimeRange(val start: ZonedDateTime, val end: ZonedDateTime, val label: String) {
    val startUtc: String get() = VaultTime.fromEpochMs(start.toInstant().toEpochMilli())
    val endUtc: String get() = VaultTime.fromEpochMs(end.toInstant().toEpochMilli())
}

/**
 * Turns the router's `time_range` slot into dates in the user's time zone, and vault timestamps
 * back into readable local times. Weeks start on Monday.
 */
class TimeRanges(private val clock: Clock) {

    private val zone get() = clock.zone
    private fun today(): LocalDate = LocalDate.now(clock)
    private fun startOf(day: LocalDate): ZonedDateTime = day.atStartOfDay(zone)

    fun now(): ZonedDateTime = ZonedDateTime.now(clock)

    /** From now until [days] days ahead. */
    fun upcoming(days: Long = 365): TimeRange = TimeRange(now(), now().plusDays(days), "coming up")

    /** The last [days] days, today included (whole days). */
    fun lastDays(days: Long): TimeRange =
        TimeRange(startOf(today().minusDays(days - 1)), startOf(today().plusDays(1)), "in the last $days days")

    /** The range for a `time_range` slot value, or null for a value this version doesn't know. */
    fun forSlot(value: String?): TimeRange? {
        val today = today()
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val firstOfMonth = today.withDayOfMonth(1)
        return when (value) {
            "today" -> TimeRange(startOf(today), startOf(today.plusDays(1)), "today")
            "tomorrow" -> TimeRange(startOf(today.plusDays(1)), startOf(today.plusDays(2)), "tomorrow")
            "yesterday" -> TimeRange(startOf(today.minusDays(1)), startOf(today), "yesterday")
            "this_week" -> TimeRange(startOf(monday), startOf(monday.plusWeeks(1)), "this week")
            "next_week" -> TimeRange(startOf(monday.plusWeeks(1)), startOf(monday.plusWeeks(2)), "next week")
            "last_week" -> TimeRange(startOf(monday.minusWeeks(1)), startOf(monday), "last week")
            "this_month" -> TimeRange(startOf(firstOfMonth), startOf(firstOfMonth.plusMonths(1)), "this month")
            "next_month" -> TimeRange(startOf(firstOfMonth.plusMonths(1)), startOf(firstOfMonth.plusMonths(2)), "next month")
            "last_month" -> TimeRange(startOf(firstOfMonth.minusMonths(1)), startOf(firstOfMonth), "last month")
            else -> calendar(value)
        }
    }

    /**
     * A specific day or month from the router: "date:2026-11-30", "date:11-30" (the nearest Nov 30,
     * before or after today), "month:2025-10", "month:10" (the nearest October).
     */
    private fun calendar(value: String?): TimeRange? {
        val v = value ?: return null
        val today = today()
        fun nearest(make: (Int) -> LocalDate?): LocalDate? =
            (today.year - 1..today.year + 1).mapNotNull(make).minByOrNull { abs(ChronoUnit.DAYS.between(today, it)) }
        fun numbers(s: String): List<Int>? = s.split('-').map { it.toIntOrNull() ?: return null }
        return when {
            v.startsWith("date:") -> {
                val n = numbers(v.removePrefix("date:")) ?: return null
                val day = when (n.size) {
                    3 -> runCatching { LocalDate.of(n[0], n[1], n[2]) }.getOrNull()
                    2 -> nearest { y -> runCatching { LocalDate.of(y, n[0], n[1]) }.getOrNull() }
                    else -> null
                } ?: return null
                val label = "on " + SHORT_DAY.format(day) + if (day.year != today.year) ", ${day.year}" else ""
                TimeRange(startOf(day), startOf(day.plusDays(1)), label)
            }
            v.startsWith("month:") -> {
                val n = numbers(v.removePrefix("month:")) ?: return null
                val first = when (n.size) {
                    2 -> runCatching { LocalDate.of(n[0], n[1], 1) }.getOrNull()
                    1 -> nearest { y -> runCatching { LocalDate.of(y, n[0], 15) }.getOrNull() }?.withDayOfMonth(1)
                    else -> null
                } ?: return null
                val label = "in " + MONTH.format(first) + if (first.year != today.year) " ${first.year}" else ""
                TimeRange(startOf(first), startOf(first.plusMonths(1)), label)
            }
            else -> null
        }
    }

    /** A vault UTC timestamp ("yyyy-MM-dd HH:mm:ss") in the user's zone. */
    fun toLocal(vaultUtc: String): ZonedDateTime =
        LocalDateTime.parse(vaultUtc.trim().replace(' ', 'T')).atZone(ZoneOffset.UTC).withZoneSameInstant(zone)

    /** "Wed, Dec 2 at 3:30 PM (in 2 days)". */
    fun describe(vaultUtc: String): String {
        val local = toLocal(vaultUtc)
        val days = ChronoUnit.DAYS.between(today(), local.toLocalDate())
        val relative = when {
            days == 0L -> "today"
            days == 1L -> "tomorrow"
            days == -1L -> "yesterday"
            days > 1 -> "in $days days"
            else -> "${-days} days ago"
        }
        return "${DISPLAY.format(local)} ($relative)"
    }

    /** A plain date ("yyyy-MM-dd") is today or later. */
    fun isTodayOrLater(isoDate: String?): Boolean =
        isoDate == null || runCatching { !LocalDate.parse(isoDate.take(10)).isBefore(today()) }.getOrDefault(true)

    private companion object {
        val DISPLAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d 'at' h:mm a", Locale.US)
        val SHORT_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)
        val MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM", Locale.US)
    }
}
