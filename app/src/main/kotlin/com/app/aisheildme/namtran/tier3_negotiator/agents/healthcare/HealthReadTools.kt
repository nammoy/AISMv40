package com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AppointmentRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorRelationshipType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationStatus
import com.app.aisheildme.namtran.tier2_vault.gateway.HealthVault
import com.app.aisheildme.namtran.tier3_negotiator.agents.TimeRanges
import com.app.aisheildme.namtran.tier3_negotiator.router.Slot
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import com.app.aisheildme.namtran.tier3_negotiator.tools.ToolCall
import com.app.aisheildme.namtran.tier3_negotiator.tools.ToolResult
import java.time.Clock
import javax.inject.Inject

/**
 * The Healthcare agent's vault reads (step 2.0c). Each one is described by a `tool_registry` row in
 * assets/agent_config/agents/healthcare.json and bound in Hilt under its [HealthTools] key.
 *
 * Answers are built from the records with fixed templates, not by the model, so they are exact,
 * instant, and work the same whether Gemini Nano is available or not. Every read goes through
 * [ConsentedHealthReads], so a category the policy did not allow is never read.
 */
object HealthTools {
    const val NEXT_APPOINTMENT = "vault.health.next_appointment"
    const val APPOINTMENTS = "vault.health.appointments"
    const val MEDICATIONS = "vault.health.medications"
    const val ALLERGIES = "vault.health.allergies"
    const val DOCTORS = "vault.health.doctors"

    /** Every health tool by key, as Hilt binds them (for tests that build agents by hand). */
    fun all(vault: HealthVault, clock: Clock): Map<String, AgentTool> = mapOf(
        NEXT_APPOINTMENT to NextAppointmentTool(vault, clock),
        APPOINTMENTS to AppointmentsTool(vault, clock),
        MEDICATIONS to MedicationsTool(vault, clock),
        ALLERGIES to AllergiesTool(vault),
        DOCTORS to DoctorsTool(vault, clock),
    )
}

private fun ToolCall.reads(vault: HealthVault) = ConsentedHealthReads(vault, consent, userId)

/** The next booked or requested appointment, optionally with one doctor. */
class NextAppointmentTool @Inject constructor(private val vault: HealthVault, private val clock: Clock) : AgentTool {
    override suspend fun invoke(call: ToolCall): ToolResult {
        val times = TimeRanges(clock)
        val doctor = call.args[Slot.DOCTOR_NAME.key]
        val range = times.upcoming()
        val upcoming = call.reads(vault).appointments(range.startUtc, range.endUtc)
            .filter { it.reservation_status in ACTIVE_BOOKINGS }
            .filter { doctor == null || it.doctor_last_name.equals(doctor, ignoreCase = true) }
        val next = upcoming.firstOrNull()
            ?: return ToolResult(
                if (doctor != null) "I found no upcoming appointment with Dr. $doctor in your vault."
                else "You have no upcoming appointments in your vault.",
                0, APPOINTMENT,
            )

        val text = buildString {
            append("Your next appointment")
            if (doctor != null) append(" with Dr. ").append(doctor)
            append(" is ").append(times.describe(next.start_time))
            withWho(next)?.let { append(" ").append(it) }
            next.organization_name?.let { append(" at ").append(it) }
            reason(next)?.let { append(": ").append(it) }
            append(".")
            if (next.reservation_status == ReservationStatus.REQUESTED) append(" It's requested but not confirmed yet.")
            if (upcoming.size > 1) append(" You have ${upcoming.size - 1} more after that.")
        }
        return ToolResult(text, 1, APPOINTMENT)
    }

    private companion object {
        val ACTIVE_BOOKINGS = setOf(ReservationStatus.REQUESTED, ReservationStatus.BOOKED, ReservationStatus.CHECKED_IN)
    }
}

/** Appointments in a time range (default: the next 90 days), optionally with one doctor. */
class AppointmentsTool @Inject constructor(private val vault: HealthVault, private val clock: Clock) : AgentTool {
    override suspend fun invoke(call: ToolCall): ToolResult {
        val times = TimeRanges(clock)
        val timeRange = call.args[Slot.TIME_RANGE.key]
        val doctor = call.args[Slot.DOCTOR_NAME.key]
        val range = times.forSlot(timeRange) ?: times.upcoming(days = 90)
        val rows = call.reads(vault).appointments(range.startUtc, range.endUtc)
            .filter { doctor == null || it.doctor_last_name.equals(doctor, ignoreCase = true) }
        val scope = buildString {
            if (doctor != null) append(" with Dr. ").append(doctor)
            append(if (timeRange == null) " coming up" else " ${range.label}")
        }
        if (rows.isEmpty()) return ToolResult("You have no appointments$scope in your vault.", 0, APPOINTMENT)

        val text = buildString {
            append(if (rows.size == 1) "You have 1 appointment$scope:" else "You have ${rows.size} appointments$scope:")
            rows.forEach { row ->
                append("\n• ").append(times.describe(row.start_time))
                withWho(row)?.let { append(" ").append(it) }
                reason(row)?.let { append(", ").append(it) }
                append(" (").append(row.reservation_status.name.lowercase().replace('_', ' ')).append(")")
            }
        }
        return ToolResult(text, rows.size, APPOINTMENT)
    }
}

/** Current medications; past ones are counted but not listed. */
class MedicationsTool @Inject constructor(private val vault: HealthVault, private val clock: Clock) : AgentTool {
    override suspend fun invoke(call: ToolCall): ToolResult {
        val times = TimeRanges(clock)
        val all = call.reads(vault).medications()
        val current = all.filter { it.status == MedicationStatus.ACTIVE && times.isTodayOrLater(it.end_date) }
        if (current.isEmpty()) return ToolResult("Your vault has no current medications.", 0, "medication")
        val text = buildString {
            append(if (current.size == 1) "You're taking 1 medication:" else "You're taking ${current.size} medications:")
            current.forEach { append("\n• ").append(describe(it)) }
            val past = all.size - current.size
            if (past > 0) append("\n($past past ${if (past == 1) "medication" else "medications"} not shown.)")
        }
        return ToolResult(text, current.size, "medication")
    }

    private fun describe(m: MedicationRow): String = buildString {
        append(m.medication_name)
        m.dose?.let { append(" ").append(it) }
        m.frequency?.let { append(", ").append(it) }
        m.doctor_last_name?.let { append(" (Dr. ").append(it).append(")") }
    }
}

/** Allergies with severity and reaction. */
class AllergiesTool @Inject constructor(private val vault: HealthVault) : AgentTool {
    override suspend fun invoke(call: ToolCall): ToolResult {
        val allergies = call.reads(vault).allergies()
        if (allergies.isEmpty()) return ToolResult("Your vault has no allergies on file.", 0, "allergy")
        val text = buildString {
            append(if (allergies.size == 1) "You have 1 allergy on file:" else "You have ${allergies.size} allergies on file:")
            allergies.forEach { a ->
                append("\n• ").append(a.allergen)
                val details = listOfNotNull(a.severity?.name?.lowercase(), a.reaction).joinToString(", ")
                if (details.isNotEmpty()) append(": ").append(details)
            }
        }
        return ToolResult(text, allergies.size, "allergy")
    }
}

/** Current doctors with contact details, or one doctor by last name. */
class DoctorsTool @Inject constructor(private val vault: HealthVault, private val clock: Clock) : AgentTool {
    override suspend fun invoke(call: ToolCall): ToolResult {
        val times = TimeRanges(clock)
        val doctor = call.args[Slot.DOCTOR_NAME.key]
        val current = call.reads(vault).doctors().filter { times.isTodayOrLater(it.active_to) }
        if (doctor != null) {
            val match = current.firstOrNull { it.last_name.equals(doctor, ignoreCase = true) }
                ?: return ToolResult("I couldn't find Dr. $doctor among your doctors.", 0, "doctor")
            return ToolResult("${describe(match)}.", 1, "doctor")
        }
        if (current.isEmpty()) return ToolResult("Your vault has no doctors on file.", 0, "doctor")
        val text = buildString {
            append(if (current.size == 1) "You have 1 doctor:" else "You have ${current.size} doctors:")
            current.forEach { append("\n• ").append(describe(it)) }
        }
        return ToolResult(text, current.size, "doctor")
    }

    private fun describe(d: DoctorRow): String = buildString {
        append("Dr. ").append(d.first_name).append(" ").append(d.last_name)
        val role = when (d.relationship_type) {
            DoctorRelationshipType.PRIMARY_CARE -> "primary care"
            DoctorRelationshipType.SPECIALIST -> d.specialty?.lowercase() ?: "specialist"
            else -> d.relationship_type.name.lowercase().replace('_', ' ')
        }
        append(", ").append(role)
        d.organization_name?.let { append(", ").append(it) }
        d.phone?.let { append(", ").append(it) }
        d.email?.let { append(", ").append(it) }
    }
}

// ---- Shared formatting ----

private const val APPOINTMENT = "appointment"
private const val SAMPLE_MARK = "(sample)"

private fun withWho(row: AppointmentRow): String? {
    val last = row.doctor_last_name ?: return null
    val name = listOfNotNull(row.doctor_first_name, last).joinToString(" ")
    return "with Dr. $name" + (row.doctor_specialty?.let { " ($it)" } ?: "")
}

/** The visit reason from the notes, without the "(sample)" marker. */
private fun reason(row: AppointmentRow): String? =
    row.notes?.removeSuffix(SAMPLE_MARK)?.trim()?.takeIf { it.isNotEmpty() }
