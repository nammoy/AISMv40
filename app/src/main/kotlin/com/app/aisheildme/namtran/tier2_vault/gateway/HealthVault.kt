package com.app.aisheildme.namtran.tier2_vault.gateway

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AppointmentRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClinicalDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationRow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Read-only health data for Tier 3, beside [VaultGateway]. Each read belongs to one data category
 * (named on the method); Tier 3 only calls a read after the policy gate has allowed that category
 * (see `ConsentedHealthReads` in tier3_negotiator). Timestamps are vault UTC strings ("yyyy-MM-dd HH:mm:ss").
 */
interface HealthVault {
    /** [DataCategory.RESERVATION_DETAILS] (+ [DataCategory.HEALTH_PROVIDERS] for the doctor). */
    suspend fun appointments(userId: Long, fromUtc: String, toUtc: String): List<AppointmentRow>

    /** [DataCategory.HEALTH_MEDICATIONS]. All statuses; the caller filters. */
    suspend fun medications(userId: Long): List<MedicationRow>

    /** [DataCategory.HEALTH_ALLERGIES]. */
    suspend fun allergies(userId: Long): List<AllergyEntity>

    /** [DataCategory.HEALTH_PROVIDERS]. All relationships; the caller filters ended ones. */
    suspend fun doctors(userId: Long): List<DoctorRow>
}

@Singleton
class RoomHealthVault @Inject constructor(
    private val dao: ClinicalDao,
) : HealthVault {
    override suspend fun appointments(userId: Long, fromUtc: String, toUtc: String) =
        dao.medicalAppointments(userId, fromUtc, toUtc).distinctBy { it.reservation_id }

    override suspend fun medications(userId: Long) = dao.userMedications(userId)
    override suspend fun allergies(userId: Long) = dao.allergies(userId)
    override suspend fun doctors(userId: Long) = dao.userDoctors(userId).distinctBy { it.doctor_id }
}
