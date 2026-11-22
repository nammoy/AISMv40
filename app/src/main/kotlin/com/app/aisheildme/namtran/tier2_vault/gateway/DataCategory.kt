package com.app.aisheildme.namtran.tier2_vault.gateway

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain.BANKING
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain.CREDIT_KARMA
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain.DOCTOR
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain.FHIR
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain.INSURANCE
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain.PERSONAL_HEALTH
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain.PURCHASE
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain.QBO
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain.RESERVATION
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain.RETAIL

/** How harmful disclosure would be. The policy engine (Tier 3) treats higher levels more strictly. */
enum class Sensitivity { LOW, MODERATE, HIGH, RESTRICTED }

/**
 * The fixed list of data categories a consent rule can name. [code] is what is stored in
 * `consent_rule.data_category` (and in `ai_request_log.requested_data`), so codes must never change;
 * add new categories instead. [domains] lists where the category is meaningful.
 */
enum class DataCategory(
    val code: String,
    val sensitivity: Sensitivity,
    val domains: Set<VaultDomain>,
) {
    // Identity and contact: shared by every domain.
    IDENTITY_NAME("identity.name", Sensitivity.LOW, VaultDomain.entries.toSet()),
    IDENTITY_DATE_OF_BIRTH("identity.date_of_birth", Sensitivity.MODERATE, VaultDomain.entries.toSet()),
    IDENTITY_GOVERNMENT_ID("identity.government_id", Sensitivity.RESTRICTED, VaultDomain.entries.toSet()),
    CONTACT_EMAIL("contact.email", Sensitivity.LOW, VaultDomain.entries.toSet()),
    CONTACT_PHONE("contact.phone", Sensitivity.MODERATE, VaultDomain.entries.toSet()),
    CONTACT_ADDRESS("contact.address", Sensitivity.MODERATE, VaultDomain.entries.toSet()),

    // Reservations (medical and other bookings).
    RESERVATION_DETAILS("reservation.details", Sensitivity.LOW, setOf(RESERVATION, DOCTOR)),

    // Healthcare.
    HEALTH_PROVIDERS("health.providers", Sensitivity.MODERATE, setOf(DOCTOR, PERSONAL_HEALTH, FHIR)),
    HEALTH_VISITS("health.visits", Sensitivity.HIGH, setOf(DOCTOR, PERSONAL_HEALTH, FHIR)),
    HEALTH_CONDITIONS("health.conditions", Sensitivity.RESTRICTED, setOf(PERSONAL_HEALTH, FHIR)),
    HEALTH_MEDICATIONS("health.medications", Sensitivity.HIGH, setOf(PERSONAL_HEALTH, FHIR)),
    HEALTH_ALLERGIES("health.allergies", Sensitivity.HIGH, setOf(PERSONAL_HEALTH, FHIR)),
    HEALTH_VITALS("health.vitals", Sensitivity.HIGH, setOf(PERSONAL_HEALTH, FHIR)),
    HEALTH_CLINICAL_RECORDS("health.clinical_records", Sensitivity.RESTRICTED, setOf(FHIR)),

    // Banking, bookkeeping and credit.
    FINANCE_ACCOUNT_SUMMARY("finance.account_summary", Sensitivity.HIGH, setOf(BANKING, QBO)),
    FINANCE_ACCOUNT_NUMBERS("finance.account_numbers", Sensitivity.RESTRICTED, setOf(BANKING, QBO)),
    FINANCE_TRANSACTIONS("finance.transactions", Sensitivity.HIGH, setOf(BANKING, QBO)),
    FINANCE_BOOKKEEPING("finance.bookkeeping", Sensitivity.MODERATE, setOf(QBO)),
    FINANCE_CREDIT_REPORT("finance.credit_report", Sensitivity.HIGH, setOf(CREDIT_KARMA)),

    // Retail.
    RETAIL_ORDERS("retail.orders", Sensitivity.MODERATE, setOf(PURCHASE, RETAIL)),
    RETAIL_RETURNS("retail.returns", Sensitivity.LOW, setOf(PURCHASE, RETAIL)),
    RETAIL_PREFERENCES("retail.preferences", Sensitivity.LOW, setOf(RETAIL)),

    // Insurance.
    INSURANCE_POLICY("insurance.policy", Sensitivity.MODERATE, setOf(INSURANCE)),
    INSURANCE_MEMBER_ID("insurance.member_id", Sensitivity.HIGH, setOf(INSURANCE)),
    INSURANCE_CLAIMS("insurance.claims", Sensitivity.HIGH, setOf(INSURANCE)),
    INSURANCE_PREMIUMS("insurance.premiums", Sensitivity.MODERATE, setOf(INSURANCE)),
    ;

    companion object {
        private val byCode = entries.associateBy { it.code }

        /** Null for codes this app version does not know; callers must treat those as not consented. */
        fun fromCode(code: String): DataCategory? = byCode[code]

        fun forDomain(domain: VaultDomain): List<DataCategory> = entries.filter { domain in it.domains }
    }
}
