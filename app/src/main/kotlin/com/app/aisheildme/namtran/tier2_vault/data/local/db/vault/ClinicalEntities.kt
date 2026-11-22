package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.ForeignKey.Companion.CASCADE
import androidx.room.Index
import androidx.room.PrimaryKey

// =========================================================
// 2. RESERVATION DATABASE
// =========================================================

@Entity(
    tableName = "reservation",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(OrganizationEntity::class, ["organization_id"], ["organization_id"]),
    ],
    indices = [
        Index(value = ["organization_id", "confirmation_number"], unique = true),
        Index(value = ["user_id", "start_time"], name = "idx_reservation_user_time"),
    ],
)
data class ReservationEntity(
    @PrimaryKey(autoGenerate = true) val reservation_id: Long = 0,
    val user_id: Long,
    val organization_id: Long? = null,
    val reservation_type: ReservationType,
    val confirmation_number: String? = null,
    val start_time: String,
    val end_time: String? = null,
    @ColumnInfo(defaultValue = "'BOOKED'")
    val reservation_status: ReservationStatus = ReservationStatus.BOOKED,
    val notes: String? = null,
)

@Entity(
    tableName = "reservation_participant",
    foreignKeys = [
        ForeignKey(ReservationEntity::class, ["reservation_id"], ["reservation_id"], onDelete = CASCADE),
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"]),
    ],
    indices = [Index("reservation_id"), Index("user_id")],
)
data class ReservationParticipantEntity(
    @PrimaryKey(autoGenerate = true) val reservation_participant_id: Long = 0,
    val reservation_id: Long,
    val user_id: Long? = null,
    val participant_name: String? = null,
    @ColumnInfo(defaultValue = "'GUEST'") val participant_role: String = "GUEST",
)

// =========================================================
// 3. DOCTOR DATABASE
// =========================================================

@Entity(
    tableName = "doctor",
    foreignKeys = [ForeignKey(OrganizationEntity::class, ["organization_id"], ["organization_id"])],
    indices = [Index(value = ["npi_number"], unique = true), Index("organization_id")],
)
data class DoctorEntity(
    @PrimaryKey(autoGenerate = true) val doctor_id: Long = 0,
    val organization_id: Long? = null,
    val first_name: String,
    val last_name: String,
    val specialty: String? = null,
    val npi_number: String? = null,
    val phone: String? = null,
    val email: String? = null,
)

@Entity(
    tableName = "user_doctor_relationship",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(DoctorEntity::class, ["doctor_id"], ["doctor_id"]),
    ],
    indices = [
        Index(value = ["user_id", "doctor_id", "relationship_type"], unique = true),
        Index("doctor_id"),
    ],
)
data class UserDoctorRelationshipEntity(
    @PrimaryKey(autoGenerate = true) val user_doctor_id: Long = 0,
    val user_id: Long,
    val doctor_id: Long,
    val relationship_type: DoctorRelationshipType,
    val active_from: String? = null,
    val active_to: String? = null,
    @ColumnInfo(defaultValue = "0") val is_primary: Boolean = false,
)

@Entity(
    tableName = "doctor_visit",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(DoctorEntity::class, ["doctor_id"], ["doctor_id"]),
        ForeignKey(ReservationEntity::class, ["reservation_id"], ["reservation_id"]),
    ],
    indices = [
        Index(value = ["user_id", "visit_date"], name = "idx_doctor_visit_user_date"),
        Index("doctor_id"),
        Index("reservation_id"),
    ],
)
data class DoctorVisitEntity(
    @PrimaryKey(autoGenerate = true) val visit_id: Long = 0,
    val user_id: Long,
    val doctor_id: Long,
    val reservation_id: Long? = null,
    val visit_date: String,
    val reason_for_visit: String? = null,
    val diagnosis_summary: String? = null,
    val treatment_summary: String? = null,
    @ColumnInfo(defaultValue = "0") val follow_up_required: Boolean = false,
)

// =========================================================
// 4. PERSONAL HEALTH INFORMATION DATABASE
// =========================================================

@Entity(
    tableName = "health_condition",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
    ],
    indices = [
        Index(value = ["user_id", "condition_name", "diagnosis_date"], unique = true),
        Index(value = ["user_id", "condition_name"], name = "idx_health_condition_user"),
    ],
)
data class HealthConditionEntity(
    @PrimaryKey(autoGenerate = true) val condition_id: Long = 0,
    val user_id: Long,
    val condition_name: String,
    val diagnosis_date: String? = null,
    @ColumnInfo(defaultValue = "'ACTIVE'") val status: ConditionStatus = ConditionStatus.ACTIVE,
    val notes: String? = null,
)

@Entity(
    tableName = "medication",
    indices = [Index(value = ["medication_name", "generic_name"], unique = true)],
)
data class MedicationEntity(
    @PrimaryKey(autoGenerate = true) val medication_id: Long = 0,
    val medication_name: String,
    val generic_name: String? = null,
    val drug_code: String? = null,
)

@Entity(
    tableName = "user_medication",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(MedicationEntity::class, ["medication_id"], ["medication_id"]),
        ForeignKey(
            entity = DoctorEntity::class,
            parentColumns = ["doctor_id"],
            childColumns = ["prescribing_doctor_id"],
        ),
    ],
    indices = [Index("user_id"), Index("medication_id"), Index("prescribing_doctor_id")],
)
data class UserMedicationEntity(
    @PrimaryKey(autoGenerate = true) val user_medication_id: Long = 0,
    val user_id: Long,
    val medication_id: Long,
    val dose: String? = null,
    val frequency: String? = null,
    val start_date: String? = null,
    val end_date: String? = null,
    val prescribing_doctor_id: Long? = null,
    @ColumnInfo(defaultValue = "'ACTIVE'") val status: MedicationStatus = MedicationStatus.ACTIVE,
)

@Entity(
    tableName = "allergy",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
    ],
    indices = [Index(value = ["user_id", "allergen"], unique = true)],
)
data class AllergyEntity(
    @PrimaryKey(autoGenerate = true) val allergy_id: Long = 0,
    val user_id: Long,
    val allergen: String,
    val reaction: String? = null,
    val severity: AllergySeverity? = null,
    val recorded_date: String? = null,
)

@Entity(
    tableName = "vital_sign",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
    ],
    indices = [Index(value = ["user_id", "measured_at"], name = "idx_vital_user_time")],
)
data class VitalSignEntity(
    @PrimaryKey(autoGenerate = true) val vital_id: Long = 0,
    val user_id: Long,
    val measured_at: String,
    val vital_type: VitalType,
    val value_numeric: Double? = null,
    val value_text: String? = null,
    val unit: String? = null,
    val source: String? = null,
)

// =========================================================
// 7. FHIR HEALTHCARE RECORDS DATABASE
// =========================================================

@Entity(
    tableName = "fhir_resource_type",
    indices = [Index(value = ["resource_type"], unique = true)],
)
data class FhirResourceTypeEntity(
    @PrimaryKey(autoGenerate = true) val fhir_resource_type_id: Long = 0,
    val resource_type: String,
)

@Entity(
    tableName = "fhir_resource",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(FhirResourceTypeEntity::class, ["fhir_resource_type_id"], ["fhir_resource_type_id"]),
        ForeignKey(
            entity = OrganizationEntity::class,
            parentColumns = ["organization_id"],
            childColumns = ["source_organization_id"],
        ),
    ],
    indices = [
        Index(
            value = ["source_organization_id", "fhir_resource_type_id", "fhir_id", "version_id"],
            unique = true,
        ),
        Index(value = ["user_id", "fhir_resource_type_id"], name = "idx_fhir_user_type"),
        Index("fhir_resource_type_id"),
    ],
)
data class FhirResourceEntity(
    @PrimaryKey(autoGenerate = true) val fhir_resource_id: Long = 0,
    val user_id: Long,
    val fhir_resource_type_id: Long,
    val source_organization_id: Long? = null,
    val fhir_id: String? = null,
    val version_id: String? = null,
    val last_updated: String? = null,
    val resource_json: String,
)

/** local_table_name/local_record_id is polymorphic: integrity is enforced by the DAO, not an FK. */
@Entity(
    tableName = "fhir_resource_link",
    foreignKeys = [
        ForeignKey(FhirResourceEntity::class, ["fhir_resource_id"], ["fhir_resource_id"], onDelete = CASCADE),
    ],
    indices = [
        Index(value = ["fhir_resource_id", "local_table_name", "local_record_id", "link_type"], unique = true),
    ],
)
data class FhirResourceLinkEntity(
    @PrimaryKey(autoGenerate = true) val fhir_resource_link_id: Long = 0,
    val fhir_resource_id: Long,
    val local_table_name: String,
    val local_record_id: Long,
    val link_type: FhirLinkType,
)
