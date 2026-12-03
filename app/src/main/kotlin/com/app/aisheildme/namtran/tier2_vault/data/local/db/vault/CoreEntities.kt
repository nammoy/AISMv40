package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.ForeignKey.Companion.CASCADE
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * 0. CORE / MAIN USER DATABASE
 * Property names intentionally match the SQL column names 1:1 so every entity can be audited
 * directly against ai_shieldme_3nf_schema-Complete.txt.
 */

@Entity(
    tableName = "individual_user",
    indices = [
        Index(value = ["external_user_uuid"], unique = true),
        Index(value = ["last_name", "first_name"], name = "idx_user_name"),
    ],
)
data class IndividualUserEntity(
    @PrimaryKey(autoGenerate = true) val user_id: Long = 0,
    val external_user_uuid: String? = null,
    val first_name: String,
    val middle_name: String? = null,
    val last_name: String,
    val date_of_birth: String? = null,
    val gender_code: String? = null,
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val created_at: String = VaultTime.now(),
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val updated_at: String = VaultTime.now(),
)

@Entity(
    tableName = "user_contact_method",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
    ],
    indices = [Index(value = ["user_id", "contact_type", "contact_value"], unique = true)],
)
data class UserContactMethodEntity(
    @PrimaryKey(autoGenerate = true) val contact_id: Long = 0,
    val user_id: Long,
    val contact_type: ContactType,
    val contact_value: String,
    @ColumnInfo(defaultValue = "0") val is_primary: Boolean = false,
    val verified_at: String? = null,
)

@Entity(
    tableName = "user_address",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
    ],
    indices = [Index("user_id")],
)
data class UserAddressEntity(
    @PrimaryKey(autoGenerate = true) val address_id: Long = 0,
    val user_id: Long,
    val address_type: AddressType,
    val line1: String,
    val line2: String? = null,
    val city: String,
    val state_region: String? = null,
    val postal_code: String? = null,
    @ColumnInfo(defaultValue = "'US'") val country_code: String = "US",
    @ColumnInfo(defaultValue = "0") val is_primary: Boolean = false,
)

@Entity(
    tableName = "organization",
    indices = [Index(value = ["organization_name", "organization_type"], unique = true)],
)
data class OrganizationEntity(
    @PrimaryKey(autoGenerate = true) val organization_id: Long = 0,
    val organization_name: String,
    val organization_type: OrganizationType,
    val tax_id: String? = null,
    val website: String? = null,
)

@Entity(
    tableName = "vendor_connection",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(OrganizationEntity::class, ["organization_id"], ["organization_id"]),
    ],
    indices = [
        Index(
            value = ["user_id", "organization_id", "connection_type", "external_account_id"],
            unique = true,
        ),
        Index("organization_id"),
    ],
)
data class VendorConnectionEntity(
    @PrimaryKey(autoGenerate = true) val connection_id: Long = 0,
    val user_id: Long,
    val organization_id: Long,
    val connection_type: ConnectionType,
    val external_account_id: String? = null,
    @ColumnInfo(defaultValue = "'PENDING'") val consent_status: ConsentStatus = ConsentStatus.PENDING,
    val consent_granted_at: String? = null,
    val consent_revoked_at: String? = null,
)

@Entity(
    tableName = "consent_rule",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
    ],
    indices = [
        Index(value = ["user_id", "domain_name", "data_category", "effective_from"], unique = true),
    ],
)
data class ConsentRuleEntity(
    @PrimaryKey(autoGenerate = true) val consent_rule_id: Long = 0,
    val user_id: Long,
    val domain_name: VaultDomain,
    val data_category: String,
    @ColumnInfo(defaultValue = "0") val allow_share: Boolean = false,
    @ColumnInfo(defaultValue = "1") val minimum_required_only: Boolean = true,
    val rule_notes: String? = null,
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val effective_from: String = VaultTime.now(),
    val effective_to: String? = null,
    /** v8: null = the rule applies to every agent in the domain; set = consent for that agent only. */
    val agent_code: String? = null,
)

/** DOMAIN LINK TABLE: registers which module records belong to the same individual. */
@Entity(
    tableName = "user_domain_record_link",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
    ],
    indices = [Index(value = ["user_id", "domain_name", "table_name", "record_id"], unique = true)],
)
data class UserDomainRecordLinkEntity(
    @PrimaryKey(autoGenerate = true) val user_domain_record_link_id: Long = 0,
    val user_id: Long,
    val domain_name: VaultDomain,
    val table_name: String,
    val record_id: Long,
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val linked_at: String = VaultTime.now(),
)

/** AI-SHIELDME REQUEST / NEGOTIATION AUDIT */
@Entity(
    tableName = "ai_request_log",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(OrganizationEntity::class, ["organization_id"], ["organization_id"]),
    ],
    indices = [
        Index(value = ["user_id", "created_at"], name = "idx_ai_request_user_date"),
        Index("organization_id"),
    ],
)
data class AiRequestLogEntity(
    @PrimaryKey(autoGenerate = true) val ai_request_id: Long = 0,
    val user_id: Long,
    val organization_id: Long? = null,
    val request_domain: AiRequestDomain,
    val requested_data: String,
    val ai_decision: AiDecision,
    val decision_reason: String? = null,
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val created_at: String = VaultTime.now(),
)
