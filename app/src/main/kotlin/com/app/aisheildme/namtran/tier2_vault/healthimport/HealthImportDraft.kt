package com.app.aisheildme.namtran.tier2_vault.healthimport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergySeverity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConditionStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VitalType

/**
 * Health records read from a file, before the user has reviewed them. Nothing here is in the vault
 * yet: [HealthRecordImporter] saves only the items the user keeps. The same model serves every file
 * format (FHIR JSON and C-CDA XML). Each item has a [key] that is unique in the draft.
 */
data class HealthImportDraft(
    /** Whose records these are, as the file says ("Alex Rivera, born 1985-04-12"), so the user can check. */
    val patient: String?,
    /** "FHIR" or "C-CDA". */
    val format: String,
    val doctors: List<ImportedDoctor> = emptyList(),
    val appointments: List<ImportedAppointment> = emptyList(),
    val medications: List<ImportedMedication> = emptyList(),
    val allergies: List<ImportedAllergy> = emptyList(),
    val conditions: List<ImportedCondition> = emptyList(),
    val vitals: List<ImportedVital> = emptyList(),
    /** The original record for each item key, kept in the vault (fhir_resource) as provenance. */
    val sources: Map<String, SourceRecord> = emptyMap(),
    /** The whole original document (a C-CDA summary), kept once when anything from it is saved. */
    val document: SourceRecord? = null,
    /** Record types (FHIR) or sections (C-CDA) the file contained but this version doesn't import, with counts. */
    val skipped: Map<String, Int> = emptyMap(),
) {
    val itemKeys: List<String> get() =
        doctors.map { it.key } + appointments.map { it.key } + medications.map { it.key } +
            allergies.map { it.key } + conditions.map { it.key } + vitals.map { it.key }

    val isEmpty: Boolean get() = itemKeys.isEmpty()
}

/**
 * The original record behind an imported item: a FHIR resource (JSON) or a C-CDA entry (XML).
 * [resourceType] is the FHIR type ("MedicationRequest") or "CDA:<kind>" ("CDA:Medication").
 */
data class SourceRecord(val resourceType: String, val id: String?, val content: String, val lastUpdated: String? = null)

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
    /** A standard drug code (RxNorm) when the file has one. */
    val drugCode: String? = null,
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

/** One measurement. Blood pressure is one item with [valueText] "128/82". */
data class ImportedVital(
    val key: String,
    /** Vault UTC timestamp. */
    val measuredUtc: String,
    val type: VitalType,
    val valueNumeric: Double? = null,
    val valueText: String? = null,
    val unit: String? = null,
    /** What the file called it ("Body weight"), for the review screen. */
    val label: String,
)
