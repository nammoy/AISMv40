package com.app.aisheildme.namtran.tier2_vault.data.local.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.DeleteColumn
import androidx.room.DeleteTable
import androidx.room.RoomDatabase
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AccountDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClassificationDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.TxnCategoryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MerchantEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.LearnedRuleEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClassificationFeedbackEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RecurringPatternEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.LocalAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankingTransactionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.PayeeRuleEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClinicalDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CommerceDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConsentRuleEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConversationDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConversationTurnEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ExecutionLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CoreDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditAccountTypeEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditBureauEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditFactorEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditInquiryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditKarmaProfileEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditRecommendationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditReportAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditReportSnapshotEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditScoreFactorResultEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditScoreHistoryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditScoreModelEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.FinanceDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ProductCatalogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.PurchaseLineItemEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.PurchaseOrderEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RetailPreferenceEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RetailProfileEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RetailReturnEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorVisitEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.FhirResourceEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.FhirResourceLinkEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.FhirResourceTypeEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.HealthConditionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceClaimEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceClaimLineEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceCoverageCategoryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceDocumentEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceMemberEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePlanEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePolicyCoverageEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePolicyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePolicyTypeEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePremiumEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceProviderEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NegotiatorTaskDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NegotiatorTaskEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationParticipantEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserDoctorRelationshipEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserMedicationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VitalSignEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserAddressEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserContactMethodEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserDomainRecordLinkEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultSchemaExtras
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VendorConnectionEntity

/**
 * AI-ShieldMe Private Vault: the 3NF schema (ai_shieldme_3nf_schema-Complete) on Room/SQLite.
 *
 * Version history (steps 2-9 only ADD tables or columns; existing rows are never touched):
 *  1  checkin_ai_summaries (original)
 *  2  core: individual_user, contacts, address, organization, vendor_connection, consent_rule,
 *     user_domain_record_link, ai_request_log
 *  3  reservation, doctor, personal health, FHIR (+ fhir_resource_type seed)
 *  4  purchase, retail, banking, QuickBooks Online, Credit Karma (+ credit reference seeds)
 *  5  insurance (+ policy type / coverage category seeds)  -> all 57 tables of the 3NF schema
 *  6  local_account: on-device sign-in (password / PIN hashes), replacing the server login
 *  7  negotiator_task: Tier 3 (AI Negotiator) task state, so a task survives process death
 *  8  conversation_history, execution_log; consent_rule.agent_code (agent framework step 2.0e)
 *  9  banking_transaction.bank_category, bank_type: the bank's own category and type words (bank file import)
 * 10  the first step that REMOVES: the qbo_* tables and insurance_premium.qbo_transaction_id go (QuickBooks only
 *     feeds bank accounts, into banking_transaction); adds bank_account.account_use + business_name and
 *     banking_transaction.purpose (personal / business)
 *
 * File name is kept as "checkin_history.db" so existing installs upgrade in place.
 */
@Database(
    version = 13,
    exportSchema = true,
    entities = [
        CheckInSummaryEntity::class,
        // v2 core
        IndividualUserEntity::class,
        UserContactMethodEntity::class,
        UserAddressEntity::class,
        OrganizationEntity::class,
        VendorConnectionEntity::class,
        ConsentRuleEntity::class,
        UserDomainRecordLinkEntity::class,
        AiRequestLogEntity::class,
        // v3 reservation / doctor / personal health / FHIR
        ReservationEntity::class,
        ReservationParticipantEntity::class,
        DoctorEntity::class,
        UserDoctorRelationshipEntity::class,
        DoctorVisitEntity::class,
        HealthConditionEntity::class,
        MedicationEntity::class,
        UserMedicationEntity::class,
        AllergyEntity::class,
        VitalSignEntity::class,
        FhirResourceTypeEntity::class,
        FhirResourceEntity::class,
        FhirResourceLinkEntity::class,
        // v4 purchase / retail / banking / Credit Karma (the QuickBooks Online tables were removed in v10)
        PurchaseOrderEntity::class,
        ProductCatalogEntity::class,
        PurchaseLineItemEntity::class,
        RetailProfileEntity::class,
        RetailPreferenceEntity::class,
        RetailReturnEntity::class,
        BankAccountEntity::class,
        BankingTransactionEntity::class,
        PayeeRuleEntity::class,
        CreditKarmaProfileEntity::class,
        CreditBureauEntity::class,
        CreditScoreModelEntity::class,
        CreditScoreHistoryEntity::class,
        CreditReportSnapshotEntity::class,
        CreditAccountTypeEntity::class,
        CreditReportAccountEntity::class,
        CreditInquiryEntity::class,
        CreditFactorEntity::class,
        CreditScoreFactorResultEntity::class,
        CreditRecommendationEntity::class,
        // v5 insurance
        InsuranceProviderEntity::class,
        InsurancePolicyTypeEntity::class,
        InsurancePlanEntity::class,
        InsurancePolicyEntity::class,
        InsuranceMemberEntity::class,
        InsuranceCoverageCategoryEntity::class,
        InsurancePolicyCoverageEntity::class,
        InsurancePremiumEntity::class,
        InsuranceClaimEntity::class,
        InsuranceClaimLineEntity::class,
        InsuranceDocumentEntity::class,
        // v6 on-device accounts
        LocalAccountEntity::class,
        // v7 AI Negotiator task state
        NegotiatorTaskEntity::class,
        // v8 conversation history and execution log
        ConversationTurnEntity::class,
        ExecutionLogEntity::class,
        // v13 transaction learning and classification
        TxnCategoryEntity::class,
        MerchantEntity::class,
        LearnedRuleEntity::class,
        ClassificationFeedbackEntity::class,
        RecurringPatternEntity::class,
    ],
    autoMigrations = [
        AutoMigration(from = 1, to = 2, spec = AppDatabase.VaultExtrasSpec::class),
        AutoMigration(from = 2, to = 3, spec = AppDatabase.VaultExtrasSpec::class),
        AutoMigration(from = 3, to = 4, spec = AppDatabase.VaultExtrasSpec::class),
        AutoMigration(from = 4, to = 5, spec = AppDatabase.VaultExtrasSpec::class),
        AutoMigration(from = 5, to = 6, spec = AppDatabase.VaultExtrasSpec::class),
        AutoMigration(from = 6, to = 7, spec = AppDatabase.VaultExtrasSpec::class),
        AutoMigration(from = 7, to = 8, spec = AppDatabase.VaultExtrasSpec::class),
        AutoMigration(from = 8, to = 9, spec = AppDatabase.VaultExtrasSpec::class),
        AutoMigration(from = 9, to = 10, spec = AppDatabase.DropQuickBooksSpec::class),
        AutoMigration(from = 10, to = 11, spec = AppDatabase.VaultExtrasSpec::class),
        AutoMigration(from = 11, to = 12, spec = AppDatabase.VaultExtrasSpec::class),
        AutoMigration(from = 12, to = 13, spec = AppDatabase.ClassificationSpec::class),
    ],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun checkInHistoryDao(): CheckInHistoryDao
    abstract fun coreDao(): CoreDao
    abstract fun clinicalDao(): ClinicalDao
    abstract fun commerceDao(): CommerceDao
    abstract fun financeDao(): FinanceDao
    abstract fun insuranceDao(): InsuranceDao
    abstract fun negotiatorTaskDao(): NegotiatorTaskDao
    abstract fun conversationDao(): ConversationDao
    abstract fun classificationDao(): ClassificationDao

    /** After each auto-migration: add CHECK triggers + seed rows for the tables now present. */
    class VaultExtrasSpec : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) = VaultSchemaExtras.apply(db)
    }

    /**
     * v10: QuickBooks only feeds bank accounts, so its own tables go (they only ever held demo imports).
     * Room rebuilds insurance_premium without qbo_transaction_id, which drops that table's triggers;
     * [VaultSchemaExtras.apply] puts them back.
     */
    @DeleteTable(tableName = "qbo_transaction_line")
    @DeleteTable(tableName = "qbo_transaction")
    @DeleteTable(tableName = "qbo_account")
    @DeleteTable(tableName = "qbo_customer")
    @DeleteTable(tableName = "qbo_vendor")
    @DeleteTable(tableName = "qbo_company")
    @DeleteColumn(tableName = "insurance_premium", columnName = "qbo_transaction_id")
    class DropQuickBooksSpec : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) = VaultSchemaExtras.apply(db)
    }

    /** v13: categories and learning tables; the user's earlier choices carry over as categories and rules. */
    class ClassificationSpec : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            VaultSchemaExtras.apply(db)
            VaultSchemaExtras.carryChoicesIntoCategories(db)
        }
    }

    /** Fresh installs: Room creates every table from the entities, then we add triggers + seeds. */
    object CreateCallback : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) = VaultSchemaExtras.apply(db)
    }

    companion object {
        const val NAME = "checkin_history.db"
    }
}
