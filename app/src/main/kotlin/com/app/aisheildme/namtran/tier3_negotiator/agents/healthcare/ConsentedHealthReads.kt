package com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AppointmentRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationRow
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier2_vault.gateway.HealthVault
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision

/** Thrown when an agent tries to read a category the policy decision did not allow. */
class NotPermittedException(val category: DataCategory) : Exception("Reading ${category.code} is not allowed")

/**
 * The only way the Healthcare agent reads the vault. Every read checks the policy decision first:
 * a category outside `decision.allowed` is never read (it throws), and doctor details on
 * appointments and medications are blanked unless [DataCategory.HEALTH_PROVIDERS] is allowed.
 */
class ConsentedHealthReads(
    private val vault: HealthVault,
    private val decision: PolicyDecision?,
    private val userId: Long,
) {
    fun allows(category: DataCategory): Boolean {
        val d = decision ?: return false
        return d.permitsUse && category in d.allowed
    }

    private fun require(category: DataCategory) {
        if (!allows(category)) throw NotPermittedException(category)
    }

    suspend fun appointments(fromUtc: String, toUtc: String): List<AppointmentRow> {
        require(DataCategory.RESERVATION_DETAILS)
        val rows = vault.appointments(userId, fromUtc, toUtc)
        return if (allows(DataCategory.HEALTH_PROVIDERS)) rows else rows.map {
            it.copy(doctor_id = null, doctor_first_name = null, doctor_last_name = null, doctor_specialty = null)
        }
    }

    suspend fun medications(): List<MedicationRow> {
        require(DataCategory.HEALTH_MEDICATIONS)
        val rows = vault.medications(userId)
        return if (allows(DataCategory.HEALTH_PROVIDERS)) rows else rows.map {
            it.copy(doctor_first_name = null, doctor_last_name = null)
        }
    }

    suspend fun allergies(): List<AllergyEntity> {
        require(DataCategory.HEALTH_ALLERGIES)
        return vault.allergies(userId)
    }

    suspend fun doctors(): List<DoctorRow> {
        require(DataCategory.HEALTH_PROVIDERS)
        return vault.doctors(userId)
    }
}
