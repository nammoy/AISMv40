package com.app.aisheildme.namtran.tier2_vault.dev

import androidx.room.withTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergySeverity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorRelationshipType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorVisitEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserDoctorRelationshipEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserMedicationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultTime
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Made-up health records for development and testing (used from the debug-only Agent Lab). Every
 * name is fictional. Sample rows are marked so they can be removed again without touching real
 * data: doctors have an NPI starting "SAMPLE", reservations a confirmation number starting "SAMPLE-".
 *
 * Dates are relative to [clock], so the data always has upcoming appointments: in 2 days, 9 days
 * and 23 days, plus a visit 3 weeks ago and one that was cancelled.
 */
@Singleton
class HealthSampleData @Inject constructor(
    private val db: AppDatabase,
    private val clock: Clock,
) {
    data class Summary(val doctors: Int, val appointments: Int, val medications: Int, val allergies: Int) {
        override fun toString() =
            "$doctors doctors, $appointments appointments, $medications medications, $allergies allergies"
    }

    private data class SampleDoctor(
        val npi: String, val first: String, val last: String, val specialty: String,
        val phone: String, val email: String, val clinic: String,
        val relationship: DoctorRelationshipType, val primary: Boolean,
    )

    private val doctors = listOf(
        SampleDoctor("SAMPLE0000001", "Priya", "Patel", "Family medicine", "(555) 010-2001", "patel@sample-clinic.test",
            "Riverside Family Clinic (sample)", DoctorRelationshipType.PRIMARY_CARE, primary = true),
        SampleDoctor("SAMPLE0000002", "Marcus", "Okafor", "Cardiology", "(555) 010-2002", "okafor@sample-heart.test",
            "Lakeview Heart Center (sample)", DoctorRelationshipType.SPECIALIST, primary = false),
        SampleDoctor("SAMPLE0000003", "Lena", "Nguyen", "Dentistry", "(555) 010-2003", "nguyen@sample-dental.test",
            "Bright Smile Dental (sample)", DoctorRelationshipType.DENTIST, primary = false),
        SampleDoctor("SAMPLE0000004", "Sofia", "Reyes", "Dermatology", "(555) 010-2004", "reyes@sample-skin.test",
            "Northside Dermatology (sample)", DoctorRelationshipType.SPECIALIST, primary = false),
    )

    suspend fun hasSampleData(userId: Long): Boolean = db.clinicalDao().sampleReservationCount(userId) > 0

    /** Adds the sample records for [userId]. Does nothing if they are already there. */
    suspend fun add(userId: Long): Summary? {
        if (hasSampleData(userId)) return null
        val clinical = db.clinicalDao()
        val core = db.coreDao()
        val zone = clock.zone
        val today = LocalDate.now(clock)
        fun at(daysFromToday: Long, hour: Int, minute: Int = 0): String =
            VaultTime.fromEpochMs(ZonedDateTime.of(today.plusDays(daysFromToday), LocalTime.of(hour, minute), zone).toInstant().toEpochMilli())

        db.withTransaction {
            val ids = doctors.associate { d ->
                val doctorId = clinical.doctorByNpi(d.npi)?.doctor_id ?: clinical.insertDoctor(
                    DoctorEntity(
                        organization_id = core.organizationId(d.clinic, OrganizationType.DOCTOR_OFFICE),
                        first_name = d.first, last_name = d.last, specialty = d.specialty,
                        npi_number = d.npi, phone = d.phone, email = d.email,
                    ),
                )
                clinical.insertDoctorRelationship(
                    UserDoctorRelationshipEntity(
                        user_id = userId, doctor_id = doctorId, relationship_type = d.relationship,
                        active_from = today.minusYears(2).toString(), is_primary = d.primary,
                    ),
                )
                d.last to doctorId
            }

            suspend fun appointment(n: Int, doctor: String, start: String, minutes: Long, status: ReservationStatus, reason: String) {
                val reservationId = clinical.insertReservation(
                    ReservationEntity(
                        user_id = userId, reservation_type = ReservationType.MEDICAL,
                        confirmation_number = "SAMPLE-$userId-$n", start_time = start,
                        end_time = VaultTime.fromEpochMs(java.time.LocalDateTime.parse(start.replace(' ', 'T'))
                            .plusMinutes(minutes).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()),
                        reservation_status = status, notes = "$reason (sample)",
                    ),
                )
                clinical.insertVisit(
                    DoctorVisitEntity(
                        user_id = userId, doctor_id = ids.getValue(doctor), reservation_id = reservationId,
                        visit_date = start.substring(0, 10), reason_for_visit = reason,
                    ),
                )
            }
            appointment(1, "Nguyen", at(2, 15, 30), 45, ReservationStatus.BOOKED, "Dental cleaning")
            appointment(2, "Okafor", at(9, 10), 30, ReservationStatus.BOOKED, "Cardiology follow-up")
            appointment(3, "Patel", at(23, 9, 15), 30, ReservationStatus.REQUESTED, "Annual physical")
            appointment(4, "Patel", at(-21, 11), 30, ReservationStatus.COMPLETED, "Blood pressure check")
            appointment(5, "Reyes", at(5, 14), 30, ReservationStatus.CANCELLED, "Skin check")

            suspend fun medication(name: String, generic: String?, dose: String, frequency: String, doctor: String, status: MedicationStatus) {
                val medId = clinical.medicationId(name, generic)
                    ?: clinical.insertMedication(MedicationEntity(medication_name = name, generic_name = generic))
                clinical.insertUserMedication(
                    UserMedicationEntity(
                        user_id = userId, medication_id = medId, dose = dose, frequency = frequency,
                        start_date = today.minusMonths(6).toString(), prescribing_doctor_id = ids.getValue(doctor),
                        status = status, end_date = if (status == MedicationStatus.STOPPED) today.minusMonths(1).toString() else null,
                    ),
                )
            }
            medication("Lisinopril", "lisinopril", "10 mg", "once daily", "Patel", MedicationStatus.ACTIVE)
            medication("Atorvastatin", "atorvastatin", "20 mg", "once daily at night", "Okafor", MedicationStatus.ACTIVE)
            medication("Vitamin D3", "cholecalciferol", "1000 IU", "once daily", "Patel", MedicationStatus.ACTIVE)
            medication("Amoxicillin", "amoxicillin", "500 mg", "three times daily", "Nguyen", MedicationStatus.STOPPED)

            // A real allergy with the same name wins: the sample one is skipped (allergy is unique on
            // user + allergen). Checked up front: a failed insert would abort the whole transaction.
            val existing = clinical.allergies(userId).map { it.allergen.lowercase() }.toSet()
            suspend fun allergy(name: String, reaction: String, severity: AllergySeverity, yearsAgo: Long) {
                if (name.lowercase() in existing) return
                clinical.insertAllergy(
                    AllergyEntity(
                        user_id = userId, allergen = name, reaction = "$reaction $SAMPLE_MARK",
                        severity = severity, recorded_date = today.minusYears(yearsAgo).toString(),
                    ),
                )
            }
            allergy("Penicillin", "hives", AllergySeverity.SEVERE, 3)
            allergy("Peanuts", "swelling", AllergySeverity.MODERATE, 5)
            allergy("Latex", "rash", AllergySeverity.MILD, 1)
        }
        return Summary(doctors = 4, appointments = 5, medications = 4, allergies = 3)
    }

    /** Removes every sample record for [userId]; real records are untouched. */
    suspend fun remove(userId: Long) {
        val clinical = db.clinicalDao()
        db.withTransaction {
            clinical.deleteSampleVisits(userId)
            clinical.deleteSampleMedications(userId)
            clinical.deleteSampleRelationships(userId)
            clinical.deleteSampleReservations(userId)
            clinical.deleteSampleAllergies(userId)
        }
    }

    companion object {
        /** Marks sample rows whose table has no other marker (allergy.reaction). */
        const val SAMPLE_MARK = "(sample)"
    }
}
