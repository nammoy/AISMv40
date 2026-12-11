package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Parts of the 3NF schema that Room entities cannot express:
 *  - CHECK constraints  -> BEFORE INSERT / BEFORE UPDATE triggers that RAISE(ABORT)
 *  - reference/seed data (INSERT OR IGNORE blocks at the end of the schema)
 *
 * Everything here is idempotent and only touches tables that already exist, so it is safe to run
 * from RoomDatabase.Callback.onCreate (fresh install) and from every migration's post step.
 * Triggers are used instead of inline CHECKs because Room creates tables itself on a fresh install
 * and SQLite cannot ALTER TABLE ... ADD CHECK afterwards; triggers behave identically on both paths.
 */
object VaultSchemaExtras {

    /** A CHECK (column IN (...)) rule. NULL passes, exactly like a SQL CHECK. */
    data class ValueCheck(val table: String, val column: String, val allowed: List<String>)

    private inline fun <reified E : Enum<E>> check(table: String, column: String) =
        ValueCheck(table, column, enumValues<E>().map { it.name })

    private fun bool(table: String, column: String) = ValueCheck(table, column, listOf("0", "1"))

    val checks: List<ValueCheck> = listOf(
        // Core
        check<ContactType>("user_contact_method", "contact_type"),
        bool("user_contact_method", "is_primary"),
        check<AddressType>("user_address", "address_type"),
        bool("user_address", "is_primary"),
        check<OrganizationType>("organization", "organization_type"),
        check<ConnectionType>("vendor_connection", "connection_type"),
        check<ConsentStatus>("vendor_connection", "consent_status"),
        check<VaultDomain>("consent_rule", "domain_name"),
        bool("consent_rule", "allow_share"),
        bool("consent_rule", "minimum_required_only"),
        check<VaultDomain>("user_domain_record_link", "domain_name"),
        check<AiRequestDomain>("ai_request_log", "request_domain"),
        check<AiDecision>("ai_request_log", "ai_decision"),
        // Purchase / Reservation / Doctor / Health
        check<PurchaseStatus>("purchase_order", "purchase_status"),
        check<ReservationType>("reservation", "reservation_type"),
        check<ReservationStatus>("reservation", "reservation_status"),
        check<DoctorRelationshipType>("user_doctor_relationship", "relationship_type"),
        bool("user_doctor_relationship", "is_primary"),
        bool("doctor_visit", "follow_up_required"),
        check<ConditionStatus>("health_condition", "status"),
        check<MedicationStatus>("user_medication", "status"),
        check<AllergySeverity>("allergy", "severity"),
        check<VitalType>("vital_sign", "vital_type"),
        // Banking / FHIR
        check<BankAccountType>("bank_account", "account_type"),
        check<BankAccountUse>("bank_account", "account_use"),
        check<BankTransactionType>("banking_transaction", "transaction_type"),
        check<BankAccountUse>("banking_transaction", "purpose"),
        check<BankAccountUse>("payee_rule", "purpose"),
        check<ClassificationSource>("banking_transaction", "category_source"),
        bool("banking_transaction", "category_confirmed"),
        check<CategoryKind>("txn_category", "kind"),
        check<RuleOrigin>("learned_rule", "created_from"),
        check<ClassificationSource>("classification_feedback", "predicted_source"),
        check<RuleScope>("classification_feedback", "scope"),
        check<RecurringCadence>("recurring_pattern", "cadence"),
        check<AmountKind>("recurring_pattern", "amount_kind"),
        bool("recurring_pattern", "active"),
        check<FhirLinkType>("fhir_resource_link", "link_type"),
        // Credit Karma
        check<CreditProfileStatus>("credit_karma_profile", "profile_status"),
        check<CreditBureauName>("credit_bureau", "bureau_name"),
        check<CreditAccountTypeName>("credit_account_type", "account_type_name"),
        check<CreditAccountStatus>("credit_report_account", "account_status"),
        check<InquiryType>("credit_inquiry", "inquiry_type"),
        check<FactorRating>("credit_score_factor_result", "factor_rating"),
        check<RecommendationType>("credit_recommendation", "recommendation_type"),
        // Insurance
        check<InsuranceProviderType>("insurance_provider", "provider_type"),
        check<NetworkType>("insurance_plan", "network_type"),
        check<MetalLevel>("insurance_plan", "metal_level"),
        check<PolicyStatus>("insurance_policy", "policy_status"),
        check<MemberRelationship>("insurance_member", "relationship_to_primary"),
        check<PremiumPaymentStatus>("insurance_premium", "payment_status"),
        check<ClaimType>("insurance_claim", "claim_type"),
        check<ClaimStatus>("insurance_claim", "claim_status"),
        check<InsuranceDocumentType>("insurance_document", "document_type"),
        // AI Negotiator
        check<NegotiatorTaskStatus>("negotiator_task", "status"),
        check<ConversationRole>("conversation_history", "role"),
        check<ExecutionStatus>("execution_log", "status"),
    )

    /** Rules that span columns. insurance_document must belong to a policy or a claim. */
    private val rowRules: List<Pair<String, String>> = listOf(
        "insurance_document" to "NEW.insurance_policy_id IS NULL AND NEW.insurance_claim_id IS NULL",
    )

    fun apply(db: SupportSQLiteDatabase) {
        val tables = existingTables(db)
        checks.filter { it.table in tables }.forEach { createCheckTriggers(db, it) }
        rowRules.filter { it.first in tables }.forEach { (table, violation) ->
            createRowRuleTriggers(db, table, violation)
        }
        seed(db, tables)
    }

    private fun existingTables(db: SupportSQLiteDatabase): Set<String> =
        db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }

    private fun createCheckTriggers(db: SupportSQLiteDatabase, check: ValueCheck) {
        val list = check.allowed.joinToString(",") { if (it == "0" || it == "1") it else "'$it'" }
        val violation = "NEW.${check.column} IS NOT NULL AND NEW.${check.column} NOT IN ($list)"
        val message = "CHECK constraint failed: ${check.table}.${check.column}"
        val base = "chk_${check.table}_${check.column}"
        db.execSQL(
            """CREATE TRIGGER IF NOT EXISTS ${base}_ins BEFORE INSERT ON ${check.table}
               WHEN $violation BEGIN SELECT RAISE(ABORT, '$message'); END""",
        )
        db.execSQL(
            """CREATE TRIGGER IF NOT EXISTS ${base}_upd BEFORE UPDATE OF ${check.column} ON ${check.table}
               WHEN $violation BEGIN SELECT RAISE(ABORT, '$message'); END""",
        )
    }

    private fun createRowRuleTriggers(db: SupportSQLiteDatabase, table: String, violation: String) {
        val message = "CHECK constraint failed: $table row rule"
        db.execSQL(
            """CREATE TRIGGER IF NOT EXISTS rule_${table}_ins BEFORE INSERT ON $table
               WHEN $violation BEGIN SELECT RAISE(ABORT, '$message'); END""",
        )
        db.execSQL(
            """CREATE TRIGGER IF NOT EXISTS rule_${table}_upd BEFORE UPDATE ON $table
               WHEN $violation BEGIN SELECT RAISE(ABORT, '$message'); END""",
        )
    }

    // ---------------------------------------------------------------- seed data

    private fun seed(db: SupportSQLiteDatabase, tables: Set<String>) {
        if ("txn_category" in tables) {
            // The five built-in categories, ids 1-5 (TxnCategories), shared by every user.
            val rows = TxnCategories.builtIn.joinToString(",") { (id, kind) -> "($id, NULL, NULL, '${TxnCategories.nameOf(kind)}', '${kind.name}')" }
            db.execSQL("INSERT OR IGNORE INTO txn_category(category_id, user_id, parent_id, name, kind) VALUES $rows")
        }
        if ("fhir_resource_type" in tables) {
            db.execSQL(
                """INSERT OR IGNORE INTO fhir_resource_type(resource_type) VALUES
                   ('Patient'),('Practitioner'),('Organization'),('Encounter'),('Condition'),
                   ('Observation'),('MedicationRequest'),('AllergyIntolerance'),('Procedure'),
                   ('DiagnosticReport'),('DocumentReference'),('Coverage'),('Claim'),
                   ('ExplanationOfBenefit')""",
            )
        }
        if ("credit_bureau" in tables) {
            db.execSQL(
                """INSERT OR IGNORE INTO credit_bureau(bureau_name) VALUES
                   ('TRANSUNION'),('EQUIFAX'),('EXPERIAN'),('OTHER')""",
            )
        }
        if ("credit_score_model" in tables) {
            // NULL model_version never collides in UNIQUE(model_name, model_version), so a plain
            // INSERT OR IGNORE would add a duplicate FICO row every run. Guard with NOT EXISTS.
            seedScoreModel(db, "VANTAGESCORE", "'3.0'", "model_version = '3.0'")
            seedScoreModel(db, "FICO", "NULL", "model_version IS NULL")
        }
        if ("credit_account_type" in tables) {
            db.execSQL(
                """INSERT OR IGNORE INTO credit_account_type(account_type_name) VALUES
                   ('CREDIT_CARD'),('MORTGAGE'),('AUTO_LOAN'),('STUDENT_LOAN'),
                   ('PERSONAL_LOAN'),('COLLECTION'),('OTHER')""",
            )
        }
        if ("credit_factor" in tables) {
            db.execSQL(
                """INSERT OR IGNORE INTO credit_factor(factor_name, factor_description) VALUES
                   ('PAYMENT_HISTORY', 'On-time and late payment pattern'),
                   ('CREDIT_UTILIZATION', 'Percentage of revolving credit limit currently used'),
                   ('CREDIT_AGE', 'Age of credit history'),
                   ('TOTAL_ACCOUNTS', 'Number and mix of credit accounts'),
                   ('HARD_INQUIRIES', 'Recent hard credit checks'),
                   ('DEROGATORY_MARKS', 'Collections, bankruptcies, or other negative marks')""",
            )
        }
        if ("insurance_policy_type" in tables) {
            db.execSQL(
                """INSERT OR IGNORE INTO insurance_policy_type(policy_type_name, policy_type_description) VALUES
                   ('HEALTH', 'Medical health insurance'),
                   ('DENTAL', 'Dental insurance'),
                   ('VISION', 'Vision insurance'),
                   ('PHARMACY', 'Prescription drug coverage'),
                   ('LIFE', 'Life insurance'),
                   ('AUTO', 'Auto insurance'),
                   ('HOME', 'Homeowners or renters insurance'),
                   ('DISABILITY', 'Short-term or long-term disability insurance'),
                   ('LONG_TERM_CARE', 'Long-term care insurance'),
                   ('TRAVEL', 'Travel insurance'),
                   ('OTHER', 'Other insurance policy type')""",
            )
        }
        if ("insurance_coverage_category" in tables) {
            db.execSQL(
                """INSERT OR IGNORE INTO insurance_coverage_category(category_name, category_description) VALUES
                   ('PREVENTIVE_CARE', 'Preventive services and screenings'),
                   ('PRIMARY_CARE', 'Primary care office visits'),
                   ('SPECIALIST', 'Specialist care'),
                   ('HOSPITAL', 'Hospital inpatient or outpatient coverage'),
                   ('EMERGENCY', 'Emergency room or urgent care'),
                   ('PRESCRIPTION', 'Prescription drug benefits'),
                   ('DENTAL_BASIC', 'Basic dental care'),
                   ('DENTAL_MAJOR', 'Major dental care'),
                   ('VISION_EXAM', 'Routine eye exam'),
                   ('AUTO_COLLISION', 'Auto collision coverage'),
                   ('AUTO_LIABILITY', 'Auto liability coverage'),
                   ('HOME_PROPERTY', 'Home property coverage'),
                   ('LIFE_BENEFIT', 'Life insurance death benefit'),
                   ('OTHER', 'Other coverage category')""",
            )
        }
    }

    /**
     * v13: the choices the user already made become categories and rules. Not spending -> Transfer;
     * spending marked business -> Business Expense, else Personal Expense (all settled, by the user).
     * Each payee rule becomes a learned rule for that payee on any account. Idempotent.
     */
    fun carryChoicesIntoCategories(db: SupportSQLiteDatabase) {
        db.execSQL(
            """UPDATE banking_transaction
               SET category_id = CASE WHEN counts_as_spending = 0 THEN ${TxnCategories.TRANSFER}
                                      WHEN purpose = 'BUSINESS' THEN ${TxnCategories.BUSINESS_EXPENSE}
                                      ELSE ${TxnCategories.PERSONAL_EXPENSE} END,
                   category_source = 'USER', category_confirmed = 1
               WHERE counts_as_spending IS NOT NULL AND category_id IS NULL""",
        )
        db.execSQL(
            """INSERT OR IGNORE INTO learned_rule(user_id, domain, scope_key, match_key, label, created_from, hits, created_at, updated_at)
               SELECT user_id, '${TxnCategories.DOMAIN}', '', payee,
                      CAST(CASE WHEN counts_as_spending = 0 THEN ${TxnCategories.TRANSFER}
                                WHEN purpose = 'BUSINESS' THEN ${TxnCategories.BUSINESS_EXPENSE}
                                ELSE ${TxnCategories.PERSONAL_EXPENSE} END AS TEXT),
                      'MIGRATED', 0, date('now'), date('now')
               FROM payee_rule WHERE counts_as_spending IS NOT NULL OR purpose IS NOT NULL""",
        )
    }

    private fun seedScoreModel(db: SupportSQLiteDatabase, name: String, versionSql: String, versionMatch: String) {
        db.execSQL(
            """INSERT INTO credit_score_model(model_name, model_version, score_min, score_max)
               SELECT '$name', $versionSql, 300, 850
               WHERE NOT EXISTS (SELECT 1 FROM credit_score_model WHERE model_name = '$name' AND $versionMatch)""",
        )
    }
}
