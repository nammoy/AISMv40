package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.ForeignKey.Companion.CASCADE
import androidx.room.Index
import androidx.room.PrimaryKey

// Personalized transaction learning and classification (docs/AISMv4_FINANCIAL_CLASSIFICATION.md), vault v13.

/**
 * A category: one of the five built-in ones (user_id null, ids 1-5, see [TxnCategories]) or a
 * subcategory the user added under one of them. [kind] decides how it counts: the two expense kinds
 * are spending, INCOME is income, TRANSFER and OTHER are neither.
 */
@Entity(
    tableName = "txn_category",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(TxnCategoryEntity::class, ["category_id"], ["parent_id"], onDelete = CASCADE),
    ],
    indices = [Index("user_id"), Index("parent_id")],
)
data class TxnCategoryEntity(
    @PrimaryKey(autoGenerate = true) val category_id: Long = 0,
    val user_id: Long? = null,
    val parent_id: Long? = null,
    val name: String,
    val kind: CategoryKind,
)

/** A payee the user has paid or been paid by, under the name the engine groups by ([payee_key]). */
@Entity(
    tableName = "merchant",
    foreignKeys = [ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE)],
    indices = [Index(value = ["user_id", "payee_key"], unique = true)],
)
data class MerchantEntity(
    @PrimaryKey(autoGenerate = true) val merchant_id: Long = 0,
    val user_id: Long,
    val payee_key: String,
    val first_seen: String,
    val last_seen: String,
    @ColumnInfo(defaultValue = "0") val transaction_count: Int = 0,
)

/**
 * A rule the user taught by confirming or correcting a classification, for any domain the learning
 * engine serves ("banking" first). [scope_key] narrows it ("account:12" = one bank account, "" = any);
 * [match_key] is what it matches (a payee key); [label] is the domain's label (a category id).
 * The most specific rule wins.
 */
@Entity(
    tableName = "learned_rule",
    foreignKeys = [ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE)],
    indices = [Index(value = ["user_id", "domain", "scope_key", "match_key"], unique = true)],
)
data class LearnedRuleEntity(
    @PrimaryKey(autoGenerate = true) val rule_id: Long = 0,
    val user_id: Long,
    val domain: String,
    @ColumnInfo(defaultValue = "''") val scope_key: String = "",
    val match_key: String,
    val label: String,
    val created_from: RuleOrigin,
    @ColumnInfo(defaultValue = "0") val hits: Int = 0,
    val created_at: String,
    val updated_at: String,
)

/** One confirmation or correction: what was predicted, by what, and what the user chose. */
@Entity(
    tableName = "classification_feedback",
    foreignKeys = [ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE)],
    indices = [Index(value = ["user_id", "domain"])],
)
data class ClassificationFeedbackEntity(
    @PrimaryKey(autoGenerate = true) val feedback_id: Long = 0,
    val user_id: Long,
    val domain: String,
    val item_id: Long,
    val match_key: String,
    val predicted_label: String? = null,
    val predicted_source: ClassificationSource? = null,
    val chosen_label: String,
    val scope: RuleScope,
    val created_at: String,
)

/** A payment that comes back every month, quarter or year from one account to one payee. */
@Entity(
    tableName = "recurring_pattern",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(BankAccountEntity::class, ["bank_account_id"], ["bank_account_id"], onDelete = CASCADE),
    ],
    indices = [Index(value = ["user_id", "bank_account_id", "payee_key", "cadence"], unique = true), Index("bank_account_id")],
)
data class RecurringPatternEntity(
    @PrimaryKey(autoGenerate = true) val pattern_id: Long = 0,
    val user_id: Long,
    val bank_account_id: Long,
    val payee_key: String,
    val cadence: RecurringCadence,
    val amount_kind: AmountKind,
    /** Signed like the transactions (money out negative). */
    val typical_amount: Double,
    val min_amount: Double,
    val max_amount: Double,
    val occurrences: Int,
    val first_date: String,
    val last_date: String,
    val next_expected: String,
    /** Still coming (its next date isn't long past). */
    @ColumnInfo(defaultValue = "1") val active: Boolean = true,
)

/** The five built-in categories, with fixed ids so code and migrations can name them. */
object TxnCategories {
    const val PERSONAL_EXPENSE = 1L
    const val BUSINESS_EXPENSE = 2L
    const val INCOME = 3L
    const val TRANSFER = 4L
    const val OTHER = 5L

    val builtIn: List<Pair<Long, CategoryKind>> = listOf(
        PERSONAL_EXPENSE to CategoryKind.PERSONAL_EXPENSE,
        BUSINESS_EXPENSE to CategoryKind.BUSINESS_EXPENSE,
        INCOME to CategoryKind.INCOME,
        TRANSFER to CategoryKind.TRANSFER,
        OTHER to CategoryKind.OTHER,
    )

    fun nameOf(kind: CategoryKind): String = when (kind) {
        CategoryKind.PERSONAL_EXPENSE -> "Personal Expense"
        CategoryKind.BUSINESS_EXPENSE -> "Business Expense"
        CategoryKind.INCOME -> "Income"
        CategoryKind.TRANSFER -> "Transfer"
        CategoryKind.OTHER -> "Other"
    }

    fun idOf(kind: CategoryKind): Long = builtIn.first { it.second == kind }.first

    /** The learning domain name banking uses in learned_rule and classification_feedback. */
    const val DOMAIN = "banking"
}
