package com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AppointmentRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorRelationshipType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier2_vault.gateway.HealthVault
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.agents.IndustryAgent
import com.app.aisheildme.namtran.tier3_negotiator.agents.TimeRanges
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.DataNeeds
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.StepResult
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskScope
import com.app.aisheildme.namtran.tier3_negotiator.router.Industry
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentKey
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.Slot
import java.time.Clock
import javax.inject.Inject

/**
 * Phase 1 Healthcare agent: answers questions from the vault, read-only.
 *
 * Answers are built from the records with fixed templates, not by the model, so they are exact,
 * instant, and work the same whether Gemini Nano is available or not. Each answer says where it
 * came from ([StepResult.Answer.provenance]).
 */
class HealthcareAgent @Inject constructor(
    private val vault: HealthVault,
    private val clock: Clock,
) : IndustryAgent {

    override val industry = Industry.HEALTHCARE
    override val intents = setOf(NEXT_APPOINTMENT, LIST_APPOINTMENTS, BOOK_APPOINTMENT, LIST_MEDICATIONS, LIST_ALLERGIES, LIST_DOCTORS)

    override fun needs(route: Route): DataNeeds = when (route.intent) {
        NEXT_APPOINTMENT.name, LIST_APPOINTMENTS.name ->
            DataNeeds(VaultDomain.DOCTOR, setOf(DataCategory.RESERVATION_DETAILS, DataCategory.HEALTH_PROVIDERS))
        LIST_DOCTORS.name ->
            DataNeeds(VaultDomain.DOCTOR, setOf(DataCategory.HEALTH_PROVIDERS))
        LIST_MEDICATIONS.name ->
            DataNeeds(VaultDomain.PERSONAL_HEALTH, setOf(DataCategory.HEALTH_MEDICATIONS, DataCategory.HEALTH_PROVIDERS))
        LIST_ALLERGIES.name ->
            DataNeeds(VaultDomain.PERSONAL_HEALTH, setOf(DataCategory.HEALTH_ALLERGIES))
        else -> DataNeeds.NONE
    }

    override suspend fun start(scope: TaskScope): StepResult {
        val route = scope.route
        if (route.intent == BOOK_APPOINTMENT.name) return bookingNotYet()

        val reads = ConsentedHealthReads(vault, scope.consent, scope.userId)
        val needs = needs(route)
        val times = TimeRanges(clock)
        val doctor = route.slots[Slot.DOCTOR_NAME.key]

        val (text, count) = when (route.intent) {
            NEXT_APPOINTMENT.name -> nextAppointment(reads, times, doctor)
            LIST_APPOINTMENTS.name -> listAppointments(reads, times, route.slots[Slot.TIME_RANGE.key], doctor)
            LIST_MEDICATIONS.name -> listMedications(reads, times)
            LIST_ALLERGIES.name -> listAllergies(reads)
            LIST_DOCTORS.name -> listDoctors(reads, times, doctor)
            else -> return StepResult.Fail("The Healthcare agent can't handle ${route.intent}.")
        }
        return StepResult.Answer(
            text = text,
            provenance = provenance(count, route.intent),
            domain = needs.domain,
            categories = needs.categories.filter { reads.allows(it) }.toSet(),
        )
    }

    /** Read-only intents never ask the user anything, so there is nothing to resume. */
    override suspend fun resume(scope: TaskScope, answer: UserAnswer): StepResult =
        StepResult.Fail("This question didn't need an answer from you. Please ask it again.")

    // ---- Intents ----

    private suspend fun nextAppointment(reads: ConsentedHealthReads, times: TimeRanges, doctor: String?): Pair<String, Int> {
        val range = times.upcoming()
        val upcoming = reads.appointments(range.startUtc, range.endUtc)
            .filter { it.reservation_status in ACTIVE_BOOKINGS }
            .filter { doctor == null || it.doctor_last_name.equals(doctor, ignoreCase = true) }
        val next = upcoming.firstOrNull()
            ?: return (if (doctor != null) "I found no upcoming appointment with Dr. $doctor in your vault."
            else "You have no upcoming appointments in your vault.") to 0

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
        return text to 1
    }

    private suspend fun listAppointments(
        reads: ConsentedHealthReads,
        times: TimeRanges,
        timeRange: String?,
        doctor: String?,
    ): Pair<String, Int> {
        val range = times.forSlot(timeRange) ?: times.upcoming(days = 90)
        val rows = reads.appointments(range.startUtc, range.endUtc)
            .filter { doctor == null || it.doctor_last_name.equals(doctor, ignoreCase = true) }
        val scope = buildString {
            if (doctor != null) append(" with Dr. ").append(doctor)
            append(if (timeRange == null) " coming up" else " ${range.label}")
        }
        if (rows.isEmpty()) return "You have no appointments$scope in your vault." to 0

        val text = buildString {
            append(if (rows.size == 1) "You have 1 appointment$scope:" else "You have ${rows.size} appointments$scope:")
            rows.forEach { row ->
                append("\n• ").append(times.describe(row.start_time))
                withWho(row)?.let { append(" ").append(it) }
                reason(row)?.let { append(", ").append(it) }
                append(" (").append(row.reservation_status.name.lowercase().replace('_', ' ')).append(")")
            }
        }
        return text to rows.size
    }

    private suspend fun listMedications(reads: ConsentedHealthReads, times: TimeRanges): Pair<String, Int> {
        val all = reads.medications()
        val current = all.filter { it.status == MedicationStatus.ACTIVE && times.isTodayOrLater(it.end_date) }
        if (current.isEmpty()) return "Your vault has no current medications." to 0
        val text = buildString {
            append(if (current.size == 1) "You're taking 1 medication:" else "You're taking ${current.size} medications:")
            current.forEach { append("\n• ").append(describe(it)) }
            val past = all.size - current.size
            if (past > 0) append("\n($past past ${if (past == 1) "medication" else "medications"} not shown.)")
        }
        return text to current.size
    }

    private suspend fun listAllergies(reads: ConsentedHealthReads): Pair<String, Int> {
        val allergies = reads.allergies()
        if (allergies.isEmpty()) return "Your vault has no allergies on file." to 0
        val text = buildString {
            append(if (allergies.size == 1) "You have 1 allergy on file:" else "You have ${allergies.size} allergies on file:")
            allergies.forEach { a ->
                append("\n• ").append(a.allergen)
                val details = listOfNotNull(a.severity?.name?.lowercase(), a.reaction).joinToString(", ")
                if (details.isNotEmpty()) append(": ").append(details)
            }
        }
        return text to allergies.size
    }

    private suspend fun listDoctors(reads: ConsentedHealthReads, times: TimeRanges, doctor: String?): Pair<String, Int> {
        val current = reads.doctors().filter { times.isTodayOrLater(it.active_to) }
        if (doctor != null) {
            val match = current.firstOrNull { it.last_name.equals(doctor, ignoreCase = true) }
                ?: return "I couldn't find Dr. $doctor among your doctors." to 0
            return "${describe(match)}." to 1
        }
        if (current.isEmpty()) return "Your vault has no doctors on file." to 0
        val text = buildString {
            append(if (current.size == 1) "You have 1 doctor:" else "You have ${current.size} doctors:")
            current.forEach { append("\n• ").append(describe(it)) }
        }
        return text to current.size
    }

    private fun bookingNotYet() = StepResult.Answer(
        text = "I can't book appointments yet. Booking sends your details to a clinic, so it needs your " +
            "approval and a connection to the clinic; that comes in a later version. For now I can tell you " +
            "your upcoming appointments and your doctors' contact details.",
        provenance = "Processed on-device · no vault data used",
    )

    // ---- Formatting ----

    private fun withWho(row: AppointmentRow): String? {
        val last = row.doctor_last_name ?: return null
        val name = listOfNotNull(row.doctor_first_name, last).joinToString(" ")
        return "with Dr. $name" + (row.doctor_specialty?.let { " ($it)" } ?: "")
    }

    /** The visit reason from the notes, without the "(sample)" marker. */
    private fun reason(row: AppointmentRow): String? =
        row.notes?.removeSuffix(SAMPLE_MARK)?.trim()?.takeIf { it.isNotEmpty() }

    private fun describe(m: MedicationRow): String = buildString {
        append(m.medication_name)
        m.dose?.let { append(" ").append(it) }
        m.frequency?.let { append(", ").append(it) }
        m.doctor_last_name?.let { append(" (Dr. ").append(it).append(")") }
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

    private fun provenance(count: Int, intent: String): String {
        val what = when (intent) {
            LIST_MEDICATIONS.name -> "medication"
            LIST_ALLERGIES.name -> "allergy"
            LIST_DOCTORS.name -> "doctor"
            else -> "appointment"
        }
        val records = when (count) {
            0 -> "no matching records"
            1 -> "1 $what record"
            else -> "$count $what records"
        }
        return "Processed on-device · source: your vault ($records)"
    }

    companion object {
        // The intents this agent's code answers. What they mean (slots, terms, read-only) is in
        // assets/agent_config/agents/healthcare.json; HealthcareAgentTest checks the two agree.
        val NEXT_APPOINTMENT = IntentKey(Industry.HEALTHCARE, "NEXT_APPOINTMENT")
        val LIST_APPOINTMENTS = IntentKey(Industry.HEALTHCARE, "LIST_APPOINTMENTS")
        val BOOK_APPOINTMENT = IntentKey(Industry.HEALTHCARE, "BOOK_APPOINTMENT")
        val LIST_MEDICATIONS = IntentKey(Industry.HEALTHCARE, "LIST_MEDICATIONS")
        val LIST_ALLERGIES = IntentKey(Industry.HEALTHCARE, "LIST_ALLERGIES")
        val LIST_DOCTORS = IntentKey(Industry.HEALTHCARE, "LIST_DOCTORS")

        private val ACTIVE_BOOKINGS = setOf(ReservationStatus.REQUESTED, ReservationStatus.BOOKED, ReservationStatus.CHECKED_IN)
        private const val SAMPLE_MARK = "(sample)"
    }
}
