package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

/*
 * Kotlin mirrors of every CHECK (col IN (...)) constraint in the AI-ShieldMe 3NF schema.
 * Room stores enums as TEXT using the constant name, so names MUST equal the SQL values.
 * VaultSchemaExtras turns these same lists into BEFORE INSERT/UPDATE triggers so the database
 * enforces them even for raw SQL, on both fresh installs and migrated installs.
 */

// ---- Core ----
enum class ContactType { EMAIL, PHONE, MOBILE, FAX, OTHER }
enum class AddressType { HOME, WORK, BILLING, SHIPPING, OTHER }
enum class OrganizationType {
    RETAILER, BANK, HEALTHCARE_PROVIDER, DOCTOR_OFFICE, QBO_COMPANY, CREDIT_BUREAU,
    CREDIT_MONITORING, INSURANCE_CARRIER, INSURANCE_AGENCY, VENDOR, OTHER,
}
enum class ConnectionType { API, FHIR, QBO, BANKING, RETAIL, CREDIT_KARMA, INSURANCE, MANUAL, OCR, OTHER }
enum class ConsentStatus { PENDING, ACTIVE, REVOKED, EXPIRED }
enum class VaultDomain {
    PURCHASE, RESERVATION, DOCTOR, PERSONAL_HEALTH, RETAIL, BANKING, FHIR, QBO, CREDIT_KARMA, INSURANCE,
}
enum class AiRequestDomain {
    PURCHASE, RESERVATION, DOCTOR, PERSONAL_HEALTH, RETAIL, BANKING, FHIR, QBO, CREDIT_KARMA, INSURANCE, GENERAL,
}
enum class AiDecision { APPROVE, DENY, ASK_USER, MASK, MINIMIZE }

// ---- Purchase / Reservation / Doctor / Health ----
enum class PurchaseStatus { PENDING, COMPLETED, CANCELLED, RETURNED, REFUNDED }
enum class ReservationType { MEDICAL, RESTAURANT, HOTEL, TRAVEL, SERVICE, OTHER }
enum class ReservationStatus { REQUESTED, BOOKED, CHECKED_IN, COMPLETED, CANCELLED, NO_SHOW }
enum class DoctorRelationshipType { PRIMARY_CARE, SPECIALIST, THERAPIST, SURGEON, DENTIST, OTHER }
enum class ConditionStatus { ACTIVE, RESOLVED, INACTIVE, UNKNOWN }
enum class MedicationStatus { ACTIVE, STOPPED, PAUSED, COMPLETED, UNKNOWN }
enum class AllergySeverity { MILD, MODERATE, SEVERE, UNKNOWN }
enum class VitalType {
    BLOOD_PRESSURE, HEART_RATE, WEIGHT, HEIGHT, TEMPERATURE, OXYGEN_SATURATION, GLUCOSE, OTHER,
}

// ---- Banking / FHIR / QBO ----
enum class BankAccountType { CHECKING, SAVINGS, CREDIT_CARD, LOAN, INVESTMENT, OTHER }
enum class BankTransactionType { DEBIT, CREDIT, TRANSFER, FEE, INTEREST, PAYMENT, OTHER }
/** Whose money an account (or one transaction, when its source says) is: the user's own or a business's; v10. */
enum class BankAccountUse { PERSONAL, BUSINESS }
enum class FhirLinkType { SOURCE_OF, DERIVED_FROM, MATCHED_TO, REFERENCE }

// ---- Credit Karma ----
enum class CreditProfileStatus { ACTIVE, INACTIVE, CLOSED, UNKNOWN }
enum class CreditBureauName { TRANSUNION, EQUIFAX, EXPERIAN, OTHER }
enum class CreditAccountTypeName {
    CREDIT_CARD, MORTGAGE, AUTO_LOAN, STUDENT_LOAN, PERSONAL_LOAN, COLLECTION, OTHER,
}
enum class CreditAccountStatus { OPEN, CLOSED, DELINQUENT, COLLECTION, UNKNOWN }
enum class InquiryType { HARD, SOFT, UNKNOWN }
enum class FactorRating { EXCELLENT, GOOD, FAIR, POOR, UNKNOWN }
enum class RecommendationType { CARD, LOAN, INSURANCE, SAVINGS, CREDIT_ACTION, OTHER }

// ---- Insurance ----
enum class InsuranceProviderType { CARRIER, AGENCY, BROKER, TPA, MARKETPLACE, GOVERNMENT, OTHER }
enum class NetworkType {
    HMO, PPO, EPO, POS, HDHP, INDEMNITY, MEDICARE_ADVANTAGE, MEDICAID_MANAGED_CARE, OTHER, UNKNOWN,
}
enum class MetalLevel { BRONZE, SILVER, GOLD, PLATINUM, CATASTROPHIC, NOT_APPLICABLE, UNKNOWN }
enum class PolicyStatus { PENDING, ACTIVE, LAPSED, CANCELLED, EXPIRED, TERMINATED, UNKNOWN }
enum class MemberRelationship { SELF, SPOUSE, CHILD, DEPENDENT, PARENT, OTHER, UNKNOWN }
enum class PremiumPaymentStatus { DUE, PAID, PARTIAL, LATE, WAIVED, CANCELLED }
enum class ClaimType {
    MEDICAL, DENTAL, VISION, PHARMACY, AUTO, HOME, LIFE, DISABILITY, LONG_TERM_CARE, TRAVEL, OTHER,
}
enum class ClaimStatus { DRAFT, SUBMITTED, IN_REVIEW, APPROVED, DENIED, PAID, CLOSED, APPEALED, UNKNOWN }
enum class InsuranceDocumentType {
    POLICY_CARD, DECLARATION_PAGE, EOB, CLAIM_FORM, BILL, AUTHORIZATION, OTHER,
}

// Transaction learning and classification (vault v13)
enum class CategoryKind { PERSONAL_EXPENSE, BUSINESS_EXPENSE, INCOME, TRANSFER, OTHER }

/** Who decided a transaction's category. USER/RULE/SIGNAL are settled; MODEL (Gemini Nano) waits for the user. */
enum class ClassificationSource { USER, RULE, SIGNAL, MODEL }

enum class RuleOrigin { CORRECTION, CONFIRMATION, MIGRATED }

/** How far a confirmation or correction reaches: this transaction, this payee on this account, or this payee anywhere. */
enum class RuleScope { TRANSACTION, ACCOUNT_PAYEE, PAYEE }

enum class RecurringCadence { MONTHLY, QUARTERLY, ANNUAL }

enum class AmountKind { FIXED, VARIABLE }
