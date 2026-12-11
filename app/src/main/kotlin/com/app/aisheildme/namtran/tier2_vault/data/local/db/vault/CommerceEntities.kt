package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.ForeignKey.Companion.CASCADE
import androidx.room.Index
import androidx.room.PrimaryKey

// =========================================================
// 1. PURCHASE DATABASE
// =========================================================

@Entity(
    tableName = "purchase_order",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(OrganizationEntity::class, ["organization_id"], ["organization_id"]),
    ],
    indices = [
        Index(value = ["organization_id", "order_number"], unique = true),
        Index(value = ["user_id", "purchase_date"], name = "idx_purchase_user_date"),
    ],
)
data class PurchaseOrderEntity(
    @PrimaryKey(autoGenerate = true) val purchase_id: Long = 0,
    val user_id: Long,
    val organization_id: Long? = null,
    val purchase_date: String,
    val order_number: String? = null,
    @ColumnInfo(defaultValue = "'COMPLETED'")
    val purchase_status: PurchaseStatus = PurchaseStatus.COMPLETED,
    @ColumnInfo(defaultValue = "'USD'") val currency_code: String = "USD",
    @ColumnInfo(defaultValue = "0") val subtotal_amount: Double = 0.0,
    @ColumnInfo(defaultValue = "0") val tax_amount: Double = 0.0,
    @ColumnInfo(defaultValue = "0") val total_amount: Double = 0.0,
)

@Entity(
    tableName = "product_catalog",
    foreignKeys = [ForeignKey(OrganizationEntity::class, ["organization_id"], ["organization_id"])],
    indices = [Index(value = ["organization_id", "sku"], unique = true)],
)
data class ProductCatalogEntity(
    @PrimaryKey(autoGenerate = true) val product_id: Long = 0,
    val organization_id: Long? = null,
    val sku: String? = null,
    val product_name: String,
    val product_category: String? = null,
    val upc_code: String? = null,
)

@Entity(
    tableName = "purchase_line_item",
    foreignKeys = [
        ForeignKey(PurchaseOrderEntity::class, ["purchase_id"], ["purchase_id"], onDelete = CASCADE),
        ForeignKey(ProductCatalogEntity::class, ["product_id"], ["product_id"]),
    ],
    indices = [Index("purchase_id"), Index("product_id")],
)
data class PurchaseLineItemEntity(
    @PrimaryKey(autoGenerate = true) val purchase_line_id: Long = 0,
    val purchase_id: Long,
    val product_id: Long? = null,
    val item_description: String,
    @ColumnInfo(defaultValue = "1") val quantity: Double = 1.0,
    @ColumnInfo(defaultValue = "0") val unit_price: Double = 0.0,
    @ColumnInfo(defaultValue = "0") val line_total: Double = 0.0,
)

// =========================================================
// 5. RETAIL DATABASE
// =========================================================

@Entity(
    tableName = "retail_profile",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(OrganizationEntity::class, ["organization_id"], ["organization_id"]),
    ],
    indices = [
        Index(value = ["user_id", "organization_id", "loyalty_number"], unique = true),
        Index("organization_id"),
    ],
)
data class RetailProfileEntity(
    @PrimaryKey(autoGenerate = true) val retail_profile_id: Long = 0,
    val user_id: Long,
    val organization_id: Long,
    val loyalty_number: String? = null,
    val membership_level: String? = null,
    val preferred_store_location: String? = null,
)

@Entity(
    tableName = "retail_preference",
    foreignKeys = [
        ForeignKey(RetailProfileEntity::class, ["retail_profile_id"], ["retail_profile_id"], onDelete = CASCADE),
    ],
    indices = [Index(value = ["retail_profile_id", "preference_name"], unique = true)],
)
data class RetailPreferenceEntity(
    @PrimaryKey(autoGenerate = true) val retail_preference_id: Long = 0,
    val retail_profile_id: Long,
    val preference_name: String,
    val preference_value: String,
)

@Entity(
    tableName = "retail_return",
    foreignKeys = [
        ForeignKey(PurchaseLineItemEntity::class, ["purchase_line_id"], ["purchase_line_id"]),
    ],
    indices = [Index("purchase_line_id")],
)
data class RetailReturnEntity(
    @PrimaryKey(autoGenerate = true) val return_id: Long = 0,
    val purchase_line_id: Long,
    val return_date: String,
    @ColumnInfo(defaultValue = "1") val quantity_returned: Double = 1.0,
    @ColumnInfo(defaultValue = "0") val refund_amount: Double = 0.0,
    val return_reason: String? = null,
)

// =========================================================
// 6. BANKING DATABASE
// =========================================================

@Entity(
    tableName = "bank_account",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(OrganizationEntity::class, ["organization_id"], ["organization_id"]),
    ],
    indices = [
        Index(value = ["user_id", "organization_id", "masked_account_number"], unique = true),
        Index("organization_id"),
    ],
)
data class BankAccountEntity(
    @PrimaryKey(autoGenerate = true) val bank_account_id: Long = 0,
    val user_id: Long,
    val organization_id: Long,
    val account_type: BankAccountType,
    val account_name: String? = null,
    val masked_account_number: String,
    @ColumnInfo(defaultValue = "'USD'") val currency_code: String = "USD",
    val opened_date: String? = null,
    val closed_date: String? = null,
    /** Personal unless the user marks it as a business account; v10. */
    @ColumnInfo(defaultValue = "'PERSONAL'") val account_use: BankAccountUse = BankAccountUse.PERSONAL,
    /** The business it belongs to ("Tran Consulting LLC"), for a business account; v10. */
    val business_name: String? = null,
    /** A credit card's statement closing day of the month (1-31, from its statement), for the card payment check; v12. */
    val statement_closing_day: Int? = null,
)

/**
 * The user's own rule for every transaction from [payee] (merchant name, else the bank's description):
 * personal or business, and whether it counts as spending. Saved when the user marks a transaction and
 * all from its payee, or on the Review payees screen; new imports from that payee follow it over
 * whatever the file says (a QuickBooks export marks every row Business). Null: no choice made; v11.
 */
@Entity(
    tableName = "payee_rule",
    primaryKeys = ["user_id", "payee"],
    foreignKeys = [ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE)],
)
data class PayeeRuleEntity(
    val user_id: Long,
    val payee: String,
    val purpose: BankAccountUse? = null,
    val counts_as_spending: Boolean? = null,
)

@Entity(
    tableName = "banking_transaction",
    foreignKeys = [
        ForeignKey(BankAccountEntity::class, ["bank_account_id"], ["bank_account_id"], onDelete = CASCADE),
        ForeignKey(TxnCategoryEntity::class, ["category_id"], ["category_id"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [
        Index(value = ["bank_account_id", "external_transaction_id"], unique = true),
        Index(value = ["bank_account_id", "transaction_date"], name = "idx_bank_txn_account_date"),
        Index("category_id"),
    ],
)
data class BankingTransactionEntity(
    @PrimaryKey(autoGenerate = true) val banking_transaction_id: Long = 0,
    val bank_account_id: Long,
    val transaction_date: String,
    val posted_date: String? = null,
    val transaction_type: BankTransactionType,
    val description: String,
    val amount: Double,
    @ColumnInfo(defaultValue = "'USD'") val currency_code: String = "USD",
    val merchant_name: String? = null,
    val external_transaction_id: String? = null,
    /** The bank's own category for it, as its file gives it ("Food & Drink"); v9. */
    val bank_category: String? = null,
    /** The bank's own word for its kind ("Sale", "Return", OFX "POS"); [transaction_type] is the vault's; v9. */
    val bank_type: String? = null,
    /**
     * Business or personal for this one transaction, when its source says (QuickBooks' Purpose column);
     * null means it follows its account's [BankAccountEntity.account_use]; v10.
     */
    val purpose: BankAccountUse? = null,
    /**
     * The user's say on whether this money out is spending (false: a transfer, loan or card payment).
     * Null: the vault's own rules decide (its type and description); v11.
     */
    val counts_as_spending: Boolean? = null,
    /**
     * When two imported files both had this transaction (one row kept, see the possible-duplicate
     * check): the ID the other file gives it. Undoing either file then keeps the row for the other; v12.
     */
    val other_file_id: String? = null,
    /** Its category ([TxnCategoryEntity]); null: not classified yet; v13. */
    val category_id: Long? = null,
    /** Who set [category_id]; v13. */
    val category_source: ClassificationSource? = null,
    /** True once settled (the user, their rule or a sure signal); a Gemini Nano suggestion stays false until the user confirms it; v13. */
    @ColumnInfo(defaultValue = "0") val category_confirmed: Boolean = false,
)

// 8. QuickBooks Online: its tables were removed in v10. QuickBooks only feeds bank accounts, so its
// bank lines are imported into banking_transaction like any bank file (decided 2026-12-07).

// =========================================================
// 9. CREDIT KARMA / CREDIT MONITORING DATABASE
// =========================================================

@Entity(
    tableName = "credit_karma_profile",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(OrganizationEntity::class, ["organization_id"], ["organization_id"]),
    ],
    indices = [
        Index(value = ["user_id", "organization_id", "external_member_id"], unique = true),
        Index(value = ["user_id"], name = "idx_ck_profile_user"),
        Index("organization_id"),
    ],
)
data class CreditKarmaProfileEntity(
    @PrimaryKey(autoGenerate = true) val credit_karma_profile_id: Long = 0,
    val user_id: Long,
    val organization_id: Long? = null,
    val external_member_id: String? = null,
    @ColumnInfo(defaultValue = "'ACTIVE'")
    val profile_status: CreditProfileStatus = CreditProfileStatus.ACTIVE,
    val connected_at: String? = null,
    val last_synced_at: String? = null,
)

@Entity(tableName = "credit_bureau", indices = [Index(value = ["bureau_name"], unique = true)])
data class CreditBureauEntity(
    @PrimaryKey(autoGenerate = true) val credit_bureau_id: Long = 0,
    val bureau_name: CreditBureauName,
)

@Entity(
    tableName = "credit_score_model",
    indices = [Index(value = ["model_name", "model_version"], unique = true)],
)
data class CreditScoreModelEntity(
    @PrimaryKey(autoGenerate = true) val credit_score_model_id: Long = 0,
    val model_name: String,
    val model_version: String? = null,
    val score_min: Long? = null,
    val score_max: Long? = null,
)

@Entity(
    tableName = "credit_score_history",
    foreignKeys = [
        ForeignKey(
            CreditKarmaProfileEntity::class, ["credit_karma_profile_id"], ["credit_karma_profile_id"],
            onDelete = CASCADE,
        ),
        ForeignKey(CreditBureauEntity::class, ["credit_bureau_id"], ["credit_bureau_id"]),
        ForeignKey(CreditScoreModelEntity::class, ["credit_score_model_id"], ["credit_score_model_id"]),
    ],
    indices = [
        Index(
            value = ["credit_karma_profile_id", "credit_bureau_id", "credit_score_model_id", "score_date"],
            unique = true,
        ),
        Index(value = ["credit_karma_profile_id", "score_date"], name = "idx_credit_score_profile_date"),
        Index("credit_bureau_id"),
        Index("credit_score_model_id"),
    ],
)
data class CreditScoreHistoryEntity(
    @PrimaryKey(autoGenerate = true) val credit_score_history_id: Long = 0,
    val credit_karma_profile_id: Long,
    val credit_bureau_id: Long,
    val credit_score_model_id: Long,
    val score_value: Long,
    val score_date: String,
    val score_band: String? = null,
    val source_reference: String? = null,
)

@Entity(
    tableName = "credit_report_snapshot",
    foreignKeys = [
        ForeignKey(
            CreditKarmaProfileEntity::class, ["credit_karma_profile_id"], ["credit_karma_profile_id"],
            onDelete = CASCADE,
        ),
        ForeignKey(CreditBureauEntity::class, ["credit_bureau_id"], ["credit_bureau_id"]),
    ],
    indices = [
        Index(value = ["credit_karma_profile_id", "credit_bureau_id", "report_date"], unique = true),
        Index(value = ["credit_karma_profile_id", "report_date"], name = "idx_credit_report_profile_date"),
        Index("credit_bureau_id"),
    ],
)
data class CreditReportSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val credit_report_snapshot_id: Long = 0,
    val credit_karma_profile_id: Long,
    val credit_bureau_id: Long,
    val report_date: String,
    val report_reference_id: String? = null,
    val raw_report_json: String? = null,
)

@Entity(
    tableName = "credit_account_type",
    indices = [Index(value = ["account_type_name"], unique = true)],
)
data class CreditAccountTypeEntity(
    @PrimaryKey(autoGenerate = true) val credit_account_type_id: Long = 0,
    val account_type_name: CreditAccountTypeName,
)

@Entity(
    tableName = "credit_report_account",
    foreignKeys = [
        ForeignKey(
            CreditReportSnapshotEntity::class, ["credit_report_snapshot_id"], ["credit_report_snapshot_id"],
            onDelete = CASCADE,
        ),
        ForeignKey(CreditAccountTypeEntity::class, ["credit_account_type_id"], ["credit_account_type_id"]),
    ],
    indices = [
        Index(value = ["credit_report_snapshot_id", "creditor_name", "masked_account_number"], unique = true),
        Index(value = ["credit_report_snapshot_id"], name = "idx_credit_account_snapshot"),
        Index("credit_account_type_id"),
    ],
)
data class CreditReportAccountEntity(
    @PrimaryKey(autoGenerate = true) val credit_report_account_id: Long = 0,
    val credit_report_snapshot_id: Long,
    val credit_account_type_id: Long,
    val creditor_name: String,
    val masked_account_number: String? = null,
    val account_status: CreditAccountStatus? = null,
    val opened_date: String? = null,
    val closed_date: String? = null,
    val credit_limit_amount: Double? = null,
    val balance_amount: Double? = null,
    val monthly_payment_amount: Double? = null,
    val last_reported_date: String? = null,
)

@Entity(
    tableName = "credit_inquiry",
    foreignKeys = [
        ForeignKey(
            CreditReportSnapshotEntity::class, ["credit_report_snapshot_id"], ["credit_report_snapshot_id"],
            onDelete = CASCADE,
        ),
    ],
    indices = [
        Index(
            value = ["credit_report_snapshot_id", "inquiry_date", "inquiry_type", "requester_name"],
            unique = true,
        ),
        Index(value = ["credit_report_snapshot_id", "inquiry_date"], name = "idx_credit_inquiry_snapshot_date"),
    ],
)
data class CreditInquiryEntity(
    @PrimaryKey(autoGenerate = true) val credit_inquiry_id: Long = 0,
    val credit_report_snapshot_id: Long,
    val inquiry_date: String,
    val inquiry_type: InquiryType,
    val requester_name: String,
    val purpose: String? = null,
)

@Entity(tableName = "credit_factor", indices = [Index(value = ["factor_name"], unique = true)])
data class CreditFactorEntity(
    @PrimaryKey(autoGenerate = true) val credit_factor_id: Long = 0,
    val factor_name: String,
    val factor_description: String? = null,
)

@Entity(
    tableName = "credit_score_factor_result",
    foreignKeys = [
        ForeignKey(
            CreditScoreHistoryEntity::class, ["credit_score_history_id"], ["credit_score_history_id"],
            onDelete = CASCADE,
        ),
        ForeignKey(CreditFactorEntity::class, ["credit_factor_id"], ["credit_factor_id"]),
    ],
    indices = [
        Index(value = ["credit_score_history_id", "credit_factor_id"], unique = true),
        Index("credit_factor_id"),
    ],
)
data class CreditScoreFactorResultEntity(
    @PrimaryKey(autoGenerate = true) val credit_score_factor_result_id: Long = 0,
    val credit_score_history_id: Long,
    val credit_factor_id: Long,
    val factor_rating: FactorRating? = null,
    val factor_value: String? = null,
)

@Entity(
    tableName = "credit_recommendation",
    foreignKeys = [
        ForeignKey(
            CreditKarmaProfileEntity::class, ["credit_karma_profile_id"], ["credit_karma_profile_id"],
            onDelete = CASCADE,
        ),
    ],
    indices = [
        Index(value = ["credit_karma_profile_id", "recommendation_type", "offer_reference_id"], unique = true),
    ],
)
data class CreditRecommendationEntity(
    @PrimaryKey(autoGenerate = true) val credit_recommendation_id: Long = 0,
    val credit_karma_profile_id: Long,
    val recommendation_type: RecommendationType,
    val provider_name: String? = null,
    val recommendation_title: String,
    val recommendation_reason: String? = null,
    val offer_reference_id: String? = null,
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val created_at: String = VaultTime.now(),
    val expires_at: String? = null,
)
