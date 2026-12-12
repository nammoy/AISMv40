package com.app.aisheildme.namtran.tier3_negotiator.agents.banking

import androidx.room.withTransaction
import com.app.aisheildme.namtran.tier2_vault.bankimport.BankFileImporter
import com.app.aisheildme.namtran.tier2_vault.bankimport.BankTransactionRules
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClassifiableTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClassificationSource
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MerchantEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RuleScope
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.TxnCategories
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.TxnCategoryEntity
import com.app.aisheildme.namtran.tier3_negotiator.learning.FeedbackLearner
import com.app.aisheildme.namtran.tier3_negotiator.learning.LabelOption
import com.app.aisheildme.namtran.tier3_negotiator.learning.LabelSuggester
import com.app.aisheildme.namtran.tier3_negotiator.learning.LearningDomain
import com.app.aisheildme.namtran.tier3_negotiator.learning.LearningEngine
import com.app.aisheildme.namtran.tier3_negotiator.learning.NanoLabelSuggester
import com.app.aisheildme.namtran.tier3_negotiator.learning.RecurringDetector
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RecurringPatternEntity
import java.time.LocalDate
import kotlin.math.abs
import javax.inject.Inject
import javax.inject.Singleton

/** Banking as a [LearningDomain]: bank transactions, labelled with category ids. */
object BankingClassificationDomain : LearningDomain<ClassifiableTransaction> {
    override val name = TxnCategories.DOMAIN

    override fun id(item: ClassifiableTransaction) = item.banking_transaction_id
    override fun matchKey(item: ClassifiableTransaction) = item.payee
    /**
     * A business account's own rules only: a payee the user marked personal on their personal accounts
     * is still business when bought on the business card.
     */
    override fun scopeKeys(item: ClassifiableTransaction) =
        if (item.onBusinessAccount) listOf(accountScope(item.bank_account_id)) else listOf(accountScope(item.bank_account_id), "")

    /** Money spent from an account the user marked as business is a business expense. */
    override fun groupDefault(item: ClassifiableTransaction): String? =
        if (item.onBusinessAccount && item.amount < 0) TxnCategories.BUSINESS_EXPENSE.toString() else null

    fun accountScope(accountId: Long) = "account:$accountId"

    private val PAY_WORDS = listOf("payroll", "direct dep", "dir dep", "salary")

    /** Sure without asking: card payments and transfers move the user's own money; interest and pay are income. */
    override fun signal(item: ClassifiableTransaction): String? {
        val d = item.description.lowercase()
        return when {
            item.description == BankFileImporter.ADJUSTMENT_DESCRIPTION -> TxnCategories.OTHER
            item.transaction_type == BankTransactionType.TRANSFER || item.transaction_type == BankTransactionType.PAYMENT ||
                BankTransactionRules.isCardPayment(item.description) || BankTransactionRules.isLoanPayment(item.description) -> TxnCategories.TRANSFER
            item.transaction_type == BankTransactionType.INTEREST && item.amount > 0 -> TxnCategories.INCOME
            item.amount > 0 && PAY_WORDS.any { it in d } -> TxnCategories.INCOME
            else -> null
        }?.toString()
    }

    override fun describe(item: ClassifiableTransaction): String {
        val direction = if (item.amount < 0) "money out" else "money in"
        val account = if (item.account_type == BankAccountType.CREDIT_CARD) "credit card" else "bank account"
        val category = item.bank_category?.takeIf { it.isNotBlank() }?.let { " (bank's category: ${it.take(40)})" }.orEmpty()
        return "$direction, $account: \"${item.payee.take(60)}\"$category"
    }

    override val modelTask =
        "You sort one person's bank and credit card transactions into categories. A business expense is " +
            "something bought for a business (software, office supplies, business travel); everyday " +
            "living costs are personal expenses. Money moved between the person's own accounts, credit " +
            "card payments and loan payments are transfers. Pay, interest and refunds received are income."
}

/**
 * The Financial Classification Agent (Tier 3): classifies the user's bank transactions with the
 * learning framework (their rules, sure signals, then Gemini Nano suggestions they confirm) and learns
 * from every confirmation and correction. All arithmetic stays in SQL and Kotlin; Nano only names a
 * category. Everything runs on the phone.
 */
@Singleton
class FinancialClassificationAgent(
    private val db: AppDatabase,
    private val suggester: LabelSuggester?,
    private val today: () -> LocalDate,
) {
    @Inject constructor(db: AppDatabase, suggester: NanoLabelSuggester) : this(db, suggester, { LocalDate.now() })

    data class Summary(val settled: Int, val suggested: Int, val unclassified: Int, val changed: Int)

    private val dao get() = db.classificationDao()

    /** The categories the user can pick from (built-in five and their own subcategories). */
    suspend fun categories(userId: Long): List<TxnCategoryEntity> = dao.categories(userId)

    /**
     * Classifies every transaction the user didn't settle themselves: rules and signals for all of
     * them, Nano ([useModel]) only for ones with no category yet. Also refreshes the merchant list.
     */
    suspend fun classify(userId: Long, useModel: Boolean = true): Summary {
        val rows = dao.classifiable(userId)
        val open = rows.filter { it.category_source != ClassificationSource.USER }
        val options = options(dao.categories(userId))
        val engine = LearningEngine(dao, if (useModel) suggester else null)
        val verdicts = engine.decide(userId, BankingClassificationDomain, open, options) { it.category_id == null }

        var changed = 0
        db.withTransaction {
            val hits = HashMap<Long, Int>()
            open.groupBy { row ->
                val v = verdicts[row.banking_transaction_id]
                when {
                    v != null -> Triple(v.label.toLong(), v.source, v.confirmed)
                    // Its rule or signal is gone: unclassified again. A model suggestion stays until the user answers it.
                    row.category_source == ClassificationSource.RULE || row.category_source == ClassificationSource.SIGNAL -> Triple(null, null, false)
                    else -> Triple(row.category_id, row.category_source, row.category_confirmed)
                }
            }.forEach { (target, group) ->
                val moved = group.filter { Triple(it.category_id, it.category_source, it.category_confirmed) != target }
                if (moved.isEmpty()) return@forEach
                moved.map { it.banking_transaction_id }.chunked(CHUNK).forEach { ids ->
                    dao.setCategory(userId, ids, target.first, target.second, target.third)
                    dao.syncSpendingColumns(ids)
                }
                // No longer settled (e.g. the account went back to personal): the old columns follow the account again.
                if (!target.third) {
                    moved.filter { it.category_confirmed }.map { it.banking_transaction_id }.chunked(CHUNK).forEach { dao.clearSpendingColumns(it) }
                }
                moved.forEach { r -> verdicts[r.banking_transaction_id]?.ruleId?.let { hits.merge(it, 1, Int::plus) } }
                changed += moved.size
            }
            hits.forEach { (ruleId, n) -> dao.addHits(ruleId, n) }
            refreshMerchants(userId, rows)
            refreshRecurring(userId, rows)
        }
        val after = dao.classifiable(userId)
        return Summary(
            settled = after.count { it.category_confirmed },
            suggested = after.count { it.category_id != null && !it.category_confirmed },
            unclassified = after.count { it.category_id == null },
            changed = changed,
        )
    }

    /**
     * The user's choice for one transaction: [categoryId] for it alone, for its payee on its account,
     * or for its payee on every account ([scope]). A payee-wide choice also applies straight away to
     * that payee's other transactions (it is the user's latest word on them) and to future imports.
     * Returns how many transactions changed, 0 when the transaction or category isn't the user's.
     */
    suspend fun choose(userId: Long, transactionId: Long, categoryId: Long, scope: RuleScope): Int {
        val rows = dao.classifiable(userId)
        val row = rows.firstOrNull { it.banking_transaction_id == transactionId } ?: return 0
        if (dao.categories(userId).none { it.category_id == categoryId }) return 0
        val accountScope = BankingClassificationDomain.accountScope(row.bank_account_id)
        // Business and personal accounts keep separate payee rules: "every transaction from this payee"
        // on a business account means on that account; on a personal one, on the personal accounts.
        val scope = if (scope == RuleScope.PAYEE && row.onBusinessAccount) RuleScope.ACCOUNT_PAYEE else scope
        val targets = when (scope) {
            RuleScope.TRANSACTION -> listOf(row)
            RuleScope.ACCOUNT_PAYEE -> rows.filter { it.payee == row.payee && it.bank_account_id == row.bank_account_id }
            RuleScope.PAYEE -> rows.filter { it.payee == row.payee && !it.onBusinessAccount }
        }
        return db.withTransaction {
            FeedbackLearner(dao).learn(
                userId, TxnCategories.DOMAIN, transactionId, row.payee, scope, accountScope,
                chosen = categoryId.toString(), predicted = row.category_id?.toString(), predictedSource = row.category_source,
                today = today().toString(),
            )
            var n = 0
            targets.map { it.banking_transaction_id }.chunked(CHUNK).forEach { ids ->
                n += dao.setCategory(userId, ids, categoryId, ClassificationSource.USER, true)
                dao.syncSpendingColumns(ids)
            }
            n
        }
    }

    /**
     * Marks an account as personal or business ([businessName] optional, business only) and
     * reclassifies: a business account's purchases become business expenses, except ones the user
     * then marks otherwise on that account. Going back to personal leaves them open for review again.
     * Returns false when the account isn't the user's.
     */
    suspend fun setAccountUse(userId: Long, accountId: Long, use: BankAccountUse, businessName: String?, useModel: Boolean = false): Boolean {
        val name = if (use == BankAccountUse.BUSINESS) businessName?.trim()?.take(80)?.ifEmpty { null } else null
        val changed = db.withTransaction {
            if (db.commerceDao().setAccountUse(userId, accountId, use, name) == 0) return@withTransaction false
            if (use == BankAccountUse.BUSINESS) dao.reopenExpenseChoices(userId, accountId)
            true
        }
        if (changed) classify(userId, useModel)
        return changed
    }

    /** Accepts what a transaction has now (e.g. a Nano suggestion) as the user's own choice. */
    suspend fun confirm(userId: Long, transactionId: Long, scope: RuleScope): Int {
        val row = dao.classifiable(userId).firstOrNull { it.banking_transaction_id == transactionId } ?: return 0
        val categoryId = row.category_id ?: return 0
        return choose(userId, transactionId, categoryId, scope)
    }

    private suspend fun refreshMerchants(userId: Long, rows: List<ClassifiableTransaction>) {
        dao.clearMerchants(userId)
        val merchants = rows.filter { it.description != BankFileImporter.ADJUSTMENT_DESCRIPTION }.groupBy { it.payee }.map { (payee, list) ->
            MerchantEntity(
                user_id = userId, payee_key = payee, first_seen = list.minOf { it.transaction_date },
                last_seen = list.maxOf { it.transaction_date }, transaction_count = list.size,
            )
        }
        if (merchants.isNotEmpty()) dao.insertMerchants(merchants)
    }

    /**
     * Finds the payments that come back monthly, quarterly or yearly: one series per account, payee
     * and direction (a refund from a payee doesn't break its bill). Rebuilt from the transactions each
     * time, so an undone import or a deleted account leaves nothing stale.
     */
    private suspend fun refreshRecurring(userId: Long, rows: List<ClassifiableTransaction>) {
        val today = today()
        val patterns = rows.filter { it.description != BankFileImporter.ADJUSTMENT_DESCRIPTION && it.amount != 0.0 }
            .groupBy { Triple(it.bank_account_id, it.payee, it.amount > 0) }
            .mapNotNull { (key, list) ->
                val points = list.map { RecurringDetector.Point(LocalDate.parse(it.transaction_date.take(10)), it.amount) }
                RecurringDetector.detect(points, today)?.let { p ->
                    RecurringPatternEntity(
                        user_id = userId, bank_account_id = key.first, payee_key = key.second, cadence = p.cadence,
                        amount_kind = p.amountKind, typical_amount = p.typical, min_amount = p.min, max_amount = p.max,
                        occurrences = p.occurrences, first_date = p.first.toString(), last_date = p.last.toString(),
                        next_expected = p.nextExpected.toString(), active = p.active,
                    )
                }
            }
            // The table keeps one per account, payee and cadence: a payee both paying and refunding monthly keeps the bigger.
            .groupBy { Triple(it.bank_account_id, it.payee_key, it.cadence) }.map { (_, same) -> same.maxBy { abs(it.typical_amount) } }
        dao.clearRecurring(userId)
        if (patterns.isNotEmpty()) dao.insertRecurring(patterns)
    }

    /** The user's recurring payments, still-coming ones first. */
    suspend fun recurring(userId: Long): List<RecurringPatternEntity> = dao.recurring(userId)

    companion object {
        private const val CHUNK = 500

        /** What the model may answer: every category, a subcategory named with its kind. */
        fun options(categories: List<TxnCategoryEntity>): List<LabelOption> {
            val names = categories.associate { it.category_id to it.name }
            return categories.map { c ->
                val hint = when {
                    c.parent_id != null -> "a kind of ${names[c.parent_id]}"
                    c.category_id == TxnCategories.OTHER -> "anything that fits nowhere else"
                    else -> ""
                }
                LabelOption(c.category_id.toString(), c.name, hint)
            }
        }
    }
}
