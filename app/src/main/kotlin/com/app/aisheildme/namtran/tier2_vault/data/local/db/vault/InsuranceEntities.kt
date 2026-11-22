package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.ForeignKey.Companion.CASCADE
import androidx.room.Index
import androidx.room.PrimaryKey

// =========================================================
// 10. INSURANCE DATABASE
// Health, dental, vision, life, auto, home, disability, long-term care, travel, other policies.
// =========================================================

@Entity(
    tableName = "insurance_provider",
    foreignKeys = [ForeignKey(OrganizationEntity::class, ["organization_id"], ["organization_id"])],
    indices = [
        Index(value = ["provider_name", "provider_type", "naic_number"], unique = true),
        Index("organization_id"),
    ],
)
data class InsuranceProviderEntity(
    @PrimaryKey(autoGenerate = true) val insurance_provider_id: Long = 0,
    val organization_id: Long? = null,
    val provider_name: String,
    val provider_type: InsuranceProviderType,
    val naic_number: String? = null,
    val phone: String? = null,
    val website: String? = null,
)

@Entity(
    tableName = "insurance_policy_type",
    indices = [Index(value = ["policy_type_name"], unique = true)],
)
data class InsurancePolicyTypeEntity(
    @PrimaryKey(autoGenerate = true) val insurance_policy_type_id: Long = 0,
    val policy_type_name: String,
    val policy_type_description: String? = null,
)

@Entity(
    tableName = "insurance_plan",
    foreignKeys = [
        ForeignKey(InsuranceProviderEntity::class, ["insurance_provider_id"], ["insurance_provider_id"]),
        ForeignKey(InsurancePolicyTypeEntity::class, ["insurance_policy_type_id"], ["insurance_policy_type_id"]),
    ],
    indices = [
        Index(value = ["insurance_provider_id", "plan_name", "plan_code"], unique = true),
        Index("insurance_policy_type_id"),
    ],
)
data class InsurancePlanEntity(
    @PrimaryKey(autoGenerate = true) val insurance_plan_id: Long = 0,
    val insurance_provider_id: Long,
    val insurance_policy_type_id: Long,
    val plan_name: String,
    val plan_code: String? = null,
    val network_type: NetworkType? = null,
    val metal_level: MetalLevel? = null,
)

@Entity(
    tableName = "insurance_policy",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(InsurancePlanEntity::class, ["insurance_plan_id"], ["insurance_plan_id"]),
        ForeignKey(
            entity = IndividualUserEntity::class,
            parentColumns = ["user_id"],
            childColumns = ["primary_insured_user_id"],
        ),
        ForeignKey(
            entity = OrganizationEntity::class,
            parentColumns = ["organization_id"],
            childColumns = ["payer_organization_id"],
        ),
    ],
    indices = [
        Index(value = ["user_id", "insurance_plan_id", "policy_number"], unique = true),
        Index(value = ["user_id", "policy_status"], name = "idx_ins_policy_user"),
        Index("insurance_plan_id"),
        Index("primary_insured_user_id"),
        Index("payer_organization_id"),
    ],
)
data class InsurancePolicyEntity(
    @PrimaryKey(autoGenerate = true) val insurance_policy_id: Long = 0,
    val user_id: Long,
    val insurance_plan_id: Long,
    val policy_number: String,
    val group_number: String? = null,
    @ColumnInfo(defaultValue = "'ACTIVE'") val policy_status: PolicyStatus = PolicyStatus.ACTIVE,
    val coverage_start_date: String,
    val coverage_end_date: String? = null,
    val primary_insured_user_id: Long? = null,
    val payer_organization_id: Long? = null,
)

@Entity(
    tableName = "insurance_member",
    foreignKeys = [
        ForeignKey(InsurancePolicyEntity::class, ["insurance_policy_id"], ["insurance_policy_id"], onDelete = CASCADE),
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"]),
    ],
    indices = [
        Index(value = ["insurance_policy_id", "member_id_number"], unique = true),
        Index(value = ["insurance_policy_id"], name = "idx_ins_member_policy"),
        Index("user_id"),
    ],
)
data class InsuranceMemberEntity(
    @PrimaryKey(autoGenerate = true) val insurance_member_id: Long = 0,
    val insurance_policy_id: Long,
    val user_id: Long? = null,
    val member_name: String? = null,
    val member_id_number: String? = null,
    val relationship_to_primary: MemberRelationship? = null,
    val effective_from: String? = null,
    val effective_to: String? = null,
)

@Entity(
    tableName = "insurance_coverage_category",
    indices = [Index(value = ["category_name"], unique = true)],
)
data class InsuranceCoverageCategoryEntity(
    @PrimaryKey(autoGenerate = true) val insurance_coverage_category_id: Long = 0,
    val category_name: String,
    val category_description: String? = null,
)

@Entity(
    tableName = "insurance_policy_coverage",
    foreignKeys = [
        ForeignKey(InsurancePolicyEntity::class, ["insurance_policy_id"], ["insurance_policy_id"], onDelete = CASCADE),
        ForeignKey(
            InsuranceCoverageCategoryEntity::class,
            ["insurance_coverage_category_id"],
            ["insurance_coverage_category_id"],
        ),
    ],
    indices = [
        Index(value = ["insurance_policy_id", "insurance_coverage_category_id", "coverage_name"], unique = true),
        Index("insurance_coverage_category_id"),
    ],
)
data class InsurancePolicyCoverageEntity(
    @PrimaryKey(autoGenerate = true) val insurance_policy_coverage_id: Long = 0,
    val insurance_policy_id: Long,
    val insurance_coverage_category_id: Long,
    val coverage_name: String,
    val coverage_limit_amount: Double? = null,
    val deductible_amount: Double? = null,
    val copay_amount: Double? = null,
    val coinsurance_percent: Double? = null,
    val out_of_pocket_max_amount: Double? = null,
    @ColumnInfo(defaultValue = "'USD'") val currency_code: String = "USD",
    val notes: String? = null,
)

@Entity(
    tableName = "insurance_premium",
    foreignKeys = [
        ForeignKey(InsurancePolicyEntity::class, ["insurance_policy_id"], ["insurance_policy_id"], onDelete = CASCADE),
        ForeignKey(
            entity = BankingTransactionEntity::class,
            parentColumns = ["banking_transaction_id"],
            childColumns = ["bank_transaction_id"],
        ),
        ForeignKey(QboTransactionEntity::class, ["qbo_transaction_id"], ["qbo_transaction_id"]),
    ],
    indices = [
        Index(value = ["insurance_policy_id", "billing_period_start", "billing_period_end"], unique = true),
        Index(value = ["insurance_policy_id", "payment_due_date"], name = "idx_ins_premium_policy_due"),
        Index("bank_transaction_id"),
        Index("qbo_transaction_id"),
    ],
)
data class InsurancePremiumEntity(
    @PrimaryKey(autoGenerate = true) val insurance_premium_id: Long = 0,
    val insurance_policy_id: Long,
    val billing_period_start: String,
    val billing_period_end: String,
    val premium_amount: Double,
    @ColumnInfo(defaultValue = "'USD'") val currency_code: String = "USD",
    val payment_due_date: String? = null,
    @ColumnInfo(defaultValue = "'DUE'")
    val payment_status: PremiumPaymentStatus = PremiumPaymentStatus.DUE,
    val bank_transaction_id: Long? = null,
    val qbo_transaction_id: Long? = null,
)

@Entity(
    tableName = "insurance_claim",
    foreignKeys = [
        ForeignKey(InsurancePolicyEntity::class, ["insurance_policy_id"], ["insurance_policy_id"], onDelete = CASCADE),
        ForeignKey(InsuranceMemberEntity::class, ["insurance_member_id"], ["insurance_member_id"]),
        ForeignKey(
            entity = OrganizationEntity::class,
            parentColumns = ["organization_id"],
            childColumns = ["provider_organization_id"],
        ),
        ForeignKey(DoctorEntity::class, ["doctor_id"], ["doctor_id"]),
        ForeignKey(FhirResourceEntity::class, ["fhir_resource_id"], ["fhir_resource_id"]),
    ],
    indices = [
        Index(value = ["insurance_policy_id", "claim_number"], unique = true),
        Index(value = ["insurance_policy_id", "service_date"], name = "idx_ins_claim_policy_date"),
        Index("insurance_member_id"),
        Index("provider_organization_id"),
        Index("doctor_id"),
        Index("fhir_resource_id"),
    ],
)
data class InsuranceClaimEntity(
    @PrimaryKey(autoGenerate = true) val insurance_claim_id: Long = 0,
    val insurance_policy_id: Long,
    val insurance_member_id: Long? = null,
    val claim_number: String,
    val claim_type: ClaimType,
    val service_date: String? = null,
    val filed_date: String? = null,
    @ColumnInfo(defaultValue = "'SUBMITTED'") val claim_status: ClaimStatus = ClaimStatus.SUBMITTED,
    val provider_organization_id: Long? = null,
    val doctor_id: Long? = null,
    @ColumnInfo(defaultValue = "0") val billed_amount: Double? = 0.0,
    @ColumnInfo(defaultValue = "0") val allowed_amount: Double? = 0.0,
    @ColumnInfo(defaultValue = "0") val paid_amount: Double? = 0.0,
    @ColumnInfo(defaultValue = "0") val patient_responsibility_amount: Double? = 0.0,
    @ColumnInfo(defaultValue = "'USD'") val currency_code: String = "USD",
    val fhir_resource_id: Long? = null,
)

@Entity(
    tableName = "insurance_claim_line",
    foreignKeys = [
        ForeignKey(InsuranceClaimEntity::class, ["insurance_claim_id"], ["insurance_claim_id"], onDelete = CASCADE),
    ],
    indices = [Index(value = ["insurance_claim_id", "line_number"], unique = true)],
)
data class InsuranceClaimLineEntity(
    @PrimaryKey(autoGenerate = true) val insurance_claim_line_id: Long = 0,
    val insurance_claim_id: Long,
    val line_number: Long,
    val service_code: String? = null,
    val service_description: String? = null,
    @ColumnInfo(defaultValue = "1") val quantity: Double? = 1.0,
    @ColumnInfo(defaultValue = "0") val billed_amount: Double? = 0.0,
    @ColumnInfo(defaultValue = "0") val allowed_amount: Double? = 0.0,
    @ColumnInfo(defaultValue = "0") val paid_amount: Double? = 0.0,
    @ColumnInfo(defaultValue = "0") val patient_responsibility_amount: Double? = 0.0,
)

/** Must reference a policy or a claim; enforced by a trigger in VaultSchemaExtras. */
@Entity(
    tableName = "insurance_document",
    foreignKeys = [
        ForeignKey(InsurancePolicyEntity::class, ["insurance_policy_id"], ["insurance_policy_id"], onDelete = CASCADE),
        ForeignKey(InsuranceClaimEntity::class, ["insurance_claim_id"], ["insurance_claim_id"], onDelete = CASCADE),
    ],
    indices = [Index("insurance_policy_id"), Index("insurance_claim_id")],
)
data class InsuranceDocumentEntity(
    @PrimaryKey(autoGenerate = true) val insurance_document_id: Long = 0,
    val insurance_policy_id: Long? = null,
    val insurance_claim_id: Long? = null,
    val document_type: InsuranceDocumentType,
    val document_title: String,
    val source_uri: String? = null,
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val imported_at: String = VaultTime.now(),
)
