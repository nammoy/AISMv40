package com.app.aisheildme.namtran.tier2_vault.healthimport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergySeverity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConditionStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationStatus

/**
 * Health records read from a file, before the user has reviewed them. Nothing here is in the vault
 * yet: [HealthRecordImporter] saves only the items the user keeps. The same model serves every file
 * format (FHIR now, C-CDA later). Each item has a [key] ("ResourceType/id") that is unique in the draft.
 */
data class HealthImportDraft(
    /** Whose records these are, as the file says ("Alex Rivera, born 1985-04-12"), so the user can check. */
    val patient: String?,
    val format: String,
    val doctors: List<ImportedDoctor> = emptyList(),
    val appointments: List<ImportedAppointment> = emptyList(),
    val medications: List<ImportedMedication> = emptyList(),
    val allergies: List<ImportedAllergy> = emptyList(),
    val conditions: List<ImportedCondition> = emptyList(),
    /** The original record for each item key, kept in the vault's fhir_resource table as provenance. */
    val sources: Map<String, SourceRecord> = emptyMap(),
    /** Record types the file contained but this version doesn't import, with counts. */
    val skipped: Map<String, Int> = emptyMap(),
) {
    val itemKeys: List<String> get() =
        doctors.map { it.key } + appointments.map { it.key } + medications.map { it.key } +
            allergies.map { it.key } + conditions.map { it.key }

    val isEmpty: Boolean get() = itemKeys.isEmpty()
}

/** The original record behind an imported item. */
data class SourceRecord(val resourceType: String, val id: String?, val json: String, val lastUpdated: String?)

data class ImportedDoctor(
    val key: String,
    val firstName: String,
    val lastName: String,
    val specialty: String? = null,
    val phone: String? = null,
    val email: String? = null,
    val organization: String? = null,
    val npi: String? = null,
)

data class ImportedAppointment(
    val key: String,
    /** Vault UTC timestamp, "yyyy-MM-dd HH:mm:ss". */
    val startUtc: String,
    val endUtc: String? = null,
    val status: ReservationStatus,
    val doctorKey: String? = null,
    val organization: String? = null,
    val reason: String? = null,
)

data class ImportedMedication(
    val key: String,
    val name: String,
    val dose: String? = null,
    val frequency: String? = null,
    val status: MedicationStatus,
    val startDate: String? = null,
    val endDate: String? = null,
    val prescriberKey: String? = null,
)

data class ImportedAllergy(
    val key: String,
    val allergen: String,
    val reaction: String? = null,
    val severity: AllergySeverity? = null,
    val recordedDate: String? = null,
)

data class ImportedCondition(
    val key: String,
    val name: String,
    val onsetDate: String? = null,
    val status: ConditionStatus,
)
