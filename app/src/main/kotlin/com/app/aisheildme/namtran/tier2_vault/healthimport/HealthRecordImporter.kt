package com.app.aisheildme.namtran.tier2_vault.healthimport

import androidx.room.withTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorRelationshipType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorVisitEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.FhirLinkType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.FhirResourceEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.FhirResourceLinkEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.FhirResourceTypeEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.HealthConditionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserDoctorRelationshipEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserMedicationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VitalSignEntity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Saves the items of a [HealthImportDraft] the user kept into the vault, in one transaction (all or
 * nothing). Each saved item is linked to its original record (fhir_resource + fhir_resource_link,
 * SOURCE_OF), which also makes the import safe to repeat: a record that was imported before is
 * skipped. An allergy or condition the vault already has is skipped too, and a doctor already among
 * the user's doctors (same NPI, or same name) is reused rather than duplicated.
 */
@Singleton
class HealthRecordImporter @Inject constructor(
    private val db: AppDatabase,
) {
    data class Result(
        val doctors: Int = 0,
        val appointments: Int = 0,
        val medications: Int = 0,
        val allergies: Int = 0,
        val conditions: Int = 0,
        val vitals: Int = 0,
        /** Kept items that were already in the vault and were not added again. */
        val alreadyInVault: Int = 0,
    ) {
        val added: Int get() = doctors + appointments + medications + allergies + conditions + vitals

        override fun toString(): String = listOf(
            doctors to "doctor", appointments to "appointment", medications to "medication",
            allergies to "allergy", conditions to "condition", vitals to "vital sign",
        ).filter { it.first > 0 }
            .joinToString(", ") { (n, what) -> "$n ${if (n == 1) what else plural(what)}" }
            .ifEmpty { "nothing new" }

        private fun plural(word: String) = if (word.endsWith("y")) word.dropLast(1) + "ies" else word + "s"
    }

    suspend fun import(userId: Long, draft: HealthImportDraft, keep: Set<String>): Result = db.withTransaction {
        val clinical = db.clinicalDao()
        val core = db.coreDao()
        var result = Result()

        /** The vault row this source record was imported into before, if any. */
        suspend fun previouslyImported(key: String, table: String): Long? {
            val source = draft.sources[key] ?: return null
            val id = source.id ?: return null
            val typeId = typeId(source.resourceType)
            val resourceId = clinical.importedResourceId(userId, typeId, id) ?: return null
            return clinical.linkedRecordId(resourceId, table) ?: -1L
        }

        suspend fun recordSource(key: String, table: String, localId: Long) {
            val source = draft.sources[key] ?: return
            val resourceId = clinical.insertFhirResource(
                FhirResourceEntity(
                    user_id = userId, fhir_resource_type_id = typeId(source.resourceType),
                    fhir_id = source.id, last_updated = source.lastUpdated, resource_json = source.content,
                ),
            )
            clinical.insertFhirLink(FhirResourceLinkEntity(fhir_resource_id = resourceId, local_table_name = table, local_record_id = localId, link_type = FhirLinkType.SOURCE_OF))
        }

        // Doctors first, so appointments and medications can point at them.
        val doctorIds = mutableMapOf<String, Long>()
        for (d in draft.doctors) {
            val before = previouslyImported(d.key, "doctor")
            if (before != null) {
                if (before > 0) doctorIds[d.key] = before
                if (d.key in keep) result = result.copy(alreadyInVault = result.alreadyInVault + 1)
                continue
            }
            if (d.key !in keep) continue
            val existing = d.npi?.let { clinical.doctorByNpi(it)?.doctor_id }
                ?: clinical.userDoctorByName(userId, d.firstName, d.lastName)
            val doctorId = existing ?: clinical.insertDoctor(
                DoctorEntity(
                    organization_id = d.organization?.let { core.organizationId(it, OrganizationType.HEALTHCARE_PROVIDER) },
                    first_name = d.firstName, last_name = d.lastName, specialty = d.specialty,
                    npi_number = d.npi, phone = d.phone, email = d.email,
                ),
            )
            val isNew = clinical.relationshipCount(userId, doctorId) == 0
            if (isNew) {
                val relationship = relationshipFor(d.specialty)
                clinical.insertDoctorRelationship(
                    UserDoctorRelationshipEntity(
                        user_id = userId, doctor_id = doctorId, relationship_type = relationship,
                        is_primary = relationship == DoctorRelationshipType.PRIMARY_CARE,
                    ),
                )
            }
            doctorIds[d.key] = doctorId
            recordSource(d.key, "doctor", doctorId)
            result = if (isNew) result.copy(doctors = result.doctors + 1) else result.copy(alreadyInVault = result.alreadyInVault + 1)
        }

        for (a in draft.appointments) {
            if (a.key !in keep) continue
            if (previouslyImported(a.key, "reservation") != null) { result = result.copy(alreadyInVault = result.alreadyInVault + 1); continue }
            val reservationId = clinical.insertReservation(
                ReservationEntity(
                    user_id = userId,
                    organization_id = a.organization?.let { core.organizationId(it, OrganizationType.HEALTHCARE_PROVIDER) },
                    reservation_type = ReservationType.MEDICAL,
                    start_time = a.startUtc, end_time = a.endUtc, reservation_status = a.status, notes = a.reason,
                ),
            )
            a.doctorKey?.let { doctorIds[it] }?.let { doctorId ->
                clinical.insertVisit(
                    DoctorVisitEntity(user_id = userId, doctor_id = doctorId, reservation_id = reservationId, visit_date = a.startUtc.take(10), reason_for_visit = a.reason),
                )
            }
            recordSource(a.key, "reservation", reservationId)
            result = result.copy(appointments = result.appointments + 1)
        }

        for (m in draft.medications) {
            if (m.key !in keep) continue
            if (previouslyImported(m.key, "user_medication") != null) { result = result.copy(alreadyInVault = result.alreadyInVault + 1); continue }
            val medicationId = clinical.medicationId(m.name, null)
                ?: clinical.insertMedication(MedicationEntity(medication_name = m.name, drug_code = m.drugCode))
            val id = clinical.insertUserMedication(
                UserMedicationEntity(
                    user_id = userId, medication_id = medicationId, dose = m.dose, frequency = m.frequency,
                    start_date = m.startDate, end_date = m.endDate, status = m.status,
                    prescribing_doctor_id = m.prescriberKey?.let { doctorIds[it] },
                ),
            )
            recordSource(m.key, "user_medication", id)
            result = result.copy(medications = result.medications + 1)
        }

        val allergensInVault = clinical.allergies(userId).map { it.allergen.lowercase() }.toMutableSet()
        for (a in draft.allergies) {
            if (a.key !in keep) continue
            if (previouslyImported(a.key, "allergy") != null || a.allergen.lowercase() in allergensInVault) {
                result = result.copy(alreadyInVault = result.alreadyInVault + 1); continue
            }
            val id = clinical.insertAllergy(AllergyEntity(user_id = userId, allergen = a.allergen, reaction = a.reaction, severity = a.severity, recorded_date = a.recordedDate))
            allergensInVault += a.allergen.lowercase()
            recordSource(a.key, "allergy", id)
            result = result.copy(allergies = result.allergies + 1)
        }

        for (c in draft.conditions) {
            if (c.key !in keep) continue
            if (previouslyImported(c.key, "health_condition") != null || clinical.conditionCount(userId, c.name, c.onsetDate) > 0) {
                result = result.copy(alreadyInVault = result.alreadyInVault + 1); continue
            }
            val id = clinical.insertCondition(HealthConditionEntity(user_id = userId, condition_name = c.name, diagnosis_date = c.onsetDate, status = c.status))
            recordSource(c.key, "health_condition", id)
            result = result.copy(conditions = result.conditions + 1)
        }

        for (v in draft.vitals) {
            if (v.key !in keep) continue
            if (previouslyImported(v.key, "vital_sign") != null) { result = result.copy(alreadyInVault = result.alreadyInVault + 1); continue }
            val id = clinical.insertVital(
                VitalSignEntity(
                    user_id = userId, measured_at = v.measuredUtc, vital_type = v.type,
                    value_numeric = v.valueNumeric, value_text = v.valueText, unit = v.unit,
                    source = "Imported from a ${draft.format} file",
                ),
            )
            recordSource(v.key, "vital_sign", id)
            result = result.copy(vitals = result.vitals + 1)
        }

        // The whole original document (C-CDA), kept once as provenance when anything from it was saved.
        val document = draft.document
        if (document != null && result.added > 0) {
            val typeId = typeId(document.resourceType)
            val known = document.id?.let { clinical.importedResourceId(userId, typeId, it) }
            if (known == null) {
                clinical.insertFhirResource(
                    FhirResourceEntity(
                        user_id = userId, fhir_resource_type_id = typeId, fhir_id = document.id,
                        last_updated = document.lastUpdated, resource_json = document.content,
                    ),
                )
            }
        }
        result
    }

    /** The fhir_resource_type row for [resourceType], added if this type wasn't seeded (e.g. Appointment). */
    private suspend fun typeId(resourceType: String): Long {
        val dao = db.clinicalDao()
        return dao.fhirTypeId(resourceType) ?: run {
            dao.insertFhirType(FhirResourceTypeEntity(resource_type = resourceType))
            dao.fhirTypeId(resourceType)!!
        }
    }

    private fun relationshipFor(specialty: String?): DoctorRelationshipType {
        val s = specialty?.lowercase() ?: return DoctorRelationshipType.OTHER
        return when {
            listOf("family", "primary", "internal medicine", "general practice").any { it in s } -> DoctorRelationshipType.PRIMARY_CARE
            "dent" in s -> DoctorRelationshipType.DENTIST
            "therap" in s || "psycholog" in s -> DoctorRelationshipType.THERAPIST
            "surg" in s -> DoctorRelationshipType.SURGEON
            else -> DoctorRelationshipType.SPECIALIST
        }
    }
}
