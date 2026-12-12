package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.app.aisheildme.namtran.tier2_vault.bankimport.BankTransactionRules

/** Categories, learned rules, feedback, merchants and recurring patterns (vault v13). */
@Dao
interface ClassificationDao {

    // ---- Categories ----

    /** The built-in five and the user's own subcategories, each parent followed by its children. */
    @Query(
        """SELECT * FROM txn_category WHERE user_id IS NULL OR user_id = :userId
           ORDER BY COALESCE(parent_id, category_id), parent_id IS NOT NULL, name""",
    )
    suspend fun categories(userId: Long): List<TxnCategoryEntity>

    @Insert
    suspend fun insertCategory(category: TxnCategoryEntity): Long

    /** Only the user's own subcategories; their transactions become unclassified (ON DELETE SET NULL). */
    @Query("DELETE FROM txn_category WHERE category_id = :categoryId AND user_id = :userId")
    suspend fun deleteCategory(userId: Long, categoryId: Long): Int

    @Query("UPDATE txn_category SET name = :name WHERE category_id = :categoryId AND user_id = :userId")
    suspend fun renameCategory(userId: Long, categoryId: Long, name: String): Int

    // ---- Learned rules and feedback (any domain) ----

    @Query("SELECT * FROM learned_rule WHERE user_id = :userId AND domain = :domain")
    suspend fun rules(userId: Long, domain: String): List<LearnedRuleEntity>

    @Query("SELECT * FROM learned_rule WHERE user_id = :userId AND domain = :domain AND scope_key = :scopeKey AND match_key = :matchKey")
    suspend fun rule(userId: Long, domain: String, scopeKey: String, matchKey: String): LearnedRuleEntity?

    @Insert
    suspend fun insertRule(rule: LearnedRuleEntity): Long

    @Query("UPDATE learned_rule SET label = :label, created_from = :origin, updated_at = :now WHERE rule_id = :ruleId")
    suspend fun updateRule(ruleId: Long, label: String, origin: RuleOrigin, now: String): Int

    @Query("UPDATE learned_rule SET hits = hits + :count WHERE rule_id = :ruleId")
    suspend fun addHits(ruleId: Long, count: Int)

    @Query("DELETE FROM learned_rule WHERE rule_id = :ruleId AND user_id = :userId")
    suspend fun deleteRule(userId: Long, ruleId: Long): Int

    @Insert
    suspend fun insertFeedback(feedback: ClassificationFeedbackEntity): Long

    /** How often each source's prediction was what the user then chose. */
    @Query(
        """SELECT predicted_source AS source, COUNT(*) AS total,
                  SUM(CASE WHEN predicted_label = chosen_label THEN 1 ELSE 0 END) AS agreed
           FROM classification_feedback
           WHERE user_id = :userId AND domain = :domain AND predicted_source IS NOT NULL
           GROUP BY predicted_source""",
    )
    suspend fun feedbackStats(userId: Long, domain: String): List<FeedbackStat>

    // ---- Banking transactions ----

    @Query(
        """SELECT t.banking_transaction_id, t.bank_account_id, a.account_type, t.transaction_date, t.description,
                  t.merchant_name, t.amount, t.transaction_type, t.bank_type, t.bank_category,
                  t.category_id, t.category_source, t.category_confirmed, a.account_use
           FROM banking_transaction t JOIN bank_account a ON a.bank_account_id = t.bank_account_id
           WHERE a.user_id = :userId""",
    )
    suspend fun classifiable(userId: Long): List<ClassifiableTransaction>

    /**
     * When an account becomes a business account, the user's earlier personal/business choices for its
     * purchases give way to it (it is their latest word on the account): they become open again, so
     * the account's rule settles them. Transfers, income and Other they chose are kept.
     */
    @Query(
        """UPDATE banking_transaction SET category_source = NULL, category_confirmed = 0
           WHERE bank_account_id = :accountId
             AND bank_account_id IN (SELECT bank_account_id FROM bank_account WHERE user_id = :userId)
             AND category_source = 'USER' AND amount < 0
             AND category_id IN (SELECT category_id FROM txn_category WHERE kind IN ('PERSONAL_EXPENSE', 'BUSINESS_EXPENSE'))""",
    )
    suspend fun reopenExpenseChoices(userId: Long, accountId: Long): Int

    /** A settled category was taken away: the older spending columns follow the account again. */
    @Query("UPDATE banking_transaction SET counts_as_spending = NULL, purpose = NULL WHERE banking_transaction_id IN (:transactionIds)")
    suspend fun clearSpendingColumns(transactionIds: List<Long>): Int

    /** Sets the category of some of the user's transactions (only the user's own are changed). */
    @Query(
        """UPDATE banking_transaction SET category_id = :categoryId, category_source = :source, category_confirmed = :confirmed
           WHERE banking_transaction_id IN (:transactionIds)
             AND bank_account_id IN (SELECT bank_account_id FROM bank_account WHERE user_id = :userId)""",
    )
    suspend fun setCategory(userId: Long, transactionIds: List<Long>, categoryId: Long?, source: ClassificationSource?, confirmed: Boolean): Int

    /**
     * Keeps the older columns the Banking agent and screens still read in step with a settled category:
     * spending only for the two expense kinds, business only for Business Expense.
     */
    @Query(
        """UPDATE banking_transaction
           SET counts_as_spending = (SELECT c.kind IN ('PERSONAL_EXPENSE', 'BUSINESS_EXPENSE') FROM txn_category c WHERE c.category_id = banking_transaction.category_id),
               purpose = CASE (SELECT c.kind FROM txn_category c WHERE c.category_id = banking_transaction.category_id)
                             WHEN 'BUSINESS_EXPENSE' THEN 'BUSINESS' WHEN 'PERSONAL_EXPENSE' THEN 'PERSONAL' ELSE purpose END
           WHERE banking_transaction_id IN (:transactionIds) AND category_confirmed = 1 AND category_id IS NOT NULL""",
    )
    suspend fun syncSpendingColumns(transactionIds: List<Long>): Int

    // ---- Merchants ----

    @Query("DELETE FROM merchant WHERE user_id = :userId")
    suspend fun clearMerchants(userId: Long)

    @Insert
    suspend fun insertMerchants(merchants: List<MerchantEntity>)

    @Query("SELECT * FROM merchant WHERE user_id = :userId ORDER BY transaction_count DESC, payee_key")
    suspend fun merchants(userId: Long): List<MerchantEntity>

    // ---- Recurring payments ----

    @Query("DELETE FROM recurring_pattern WHERE user_id = :userId")
    suspend fun clearRecurring(userId: Long)

    @Insert
    suspend fun insertRecurring(patterns: List<RecurringPatternEntity>)

    /** Still-coming ones first, then by next date. */
    @Query("SELECT * FROM recurring_pattern WHERE user_id = :userId ORDER BY active DESC, next_expected, payee_key")
    suspend fun recurring(userId: Long): List<RecurringPatternEntity>
}

data class FeedbackStat(val source: ClassificationSource, val total: Int, val agreed: Int)

/** A bank transaction as the classification engine reads it. */
data class ClassifiableTransaction(
    val banking_transaction_id: Long,
    val bank_account_id: Long,
    val account_type: BankAccountType,
    val transaction_date: String,
    val description: String,
    val merchant_name: String?,
    val amount: Double,
    val transaction_type: BankTransactionType,
    val bank_type: String?,
    val bank_category: String?,
    val category_id: Long?,
    val category_source: ClassificationSource?,
    val category_confirmed: Boolean,
    /** Whether the user marked the account as personal or business. */
    val account_use: BankAccountUse = BankAccountUse.PERSONAL,
) {
    val onBusinessAccount: Boolean get() = account_use == BankAccountUse.BUSINESS
    val payee: String get() = BankTransactionRules.payeeOf(merchant_name, description)
}
