package com.app.aisheildme.namtran.tier3_negotiator.learning

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClassificationDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClassificationFeedbackEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClassificationSource
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.LearnedRuleEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RuleOrigin
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RuleScope

/**
 * The personalized learning framework, domain-neutral (docs/AISMv4_FINANCIAL_CLASSIFICATION.md).
 * A domain (banking first; retail, insurance, healthcare later) says what its items are, which labels
 * they can take and which signals are sure; the engine applies, in order:
 *
 *  1. the user's learned rules, most specific scope first,
 *  2. the domain's sure signals,
 *  3. a default the user set for a whole group of items (e.g. "this account is for business"),
 *  4. a suggestion from the on-device model, for items nothing else covers (never settled: the
 *     user confirms it),
 *
 * and the [FeedbackLearner] turns each confirmation or correction into a rule. Nothing is retrained;
 * the assistant improves from the user's own rules, kept in the encrypted vault.
 */
interface LearningDomain<I> {
    /** The name rules and feedback are kept under ("banking"). */
    val name: String

    fun id(item: I): Long

    /** What rules match on (a payee key). */
    fun matchKey(item: I): String

    /** Rule scopes for this item, most specific first, ending with "" (any). */
    fun scopeKeys(item: I): List<String>

    /** A label the domain is sure of without the user (e.g. a card payment is a transfer), or null. */
    fun signal(item: I): String?

    /** A label the user set for the item's whole group (settled, but after rules and signals), or null. */
    fun groupDefault(item: I): String? = null

    /** One line describing the item to the model: no account numbers. */
    fun describe(item: I): String

    /** What the model is told the task is. */
    val modelTask: String
}

/** A label an item can take, as the model is shown it. */
data class LabelOption(val key: String, val name: String, val hint: String = "")

data class Verdict(val label: String, val source: ClassificationSource, val confirmed: Boolean, val ruleId: Long? = null)

/** Suggests labels for items no rule or signal covers. */
interface LabelSuggester {
    /** Item id -> label key, only for items it is willing to label; empty when the model isn't available. */
    suspend fun suggest(task: String, options: List<LabelOption>, items: List<Pair<Long, String>>): Map<Long, String>
}

class LearningEngine(
    private val dao: ClassificationDao,
    private val suggester: LabelSuggester?,
) {
    /**
     * A verdict for each item that gets one. [askModel] says which items may go to the model (e.g.
     * only ones with no suggestion yet, so the same item isn't asked again on every run).
     */
    suspend fun <I> decide(
        userId: Long,
        domain: LearningDomain<I>,
        items: List<I>,
        options: List<LabelOption>,
        askModel: (I) -> Boolean = { true },
    ): Map<Long, Verdict> {
        val valid = options.mapTo(HashSet()) { it.key }
        val rules: Map<Pair<String, String>, LearnedRuleEntity> =
            dao.rules(userId, domain.name).filter { it.label in valid }.associateBy { it.scope_key to it.match_key }
        val out = HashMap<Long, Verdict>()
        val forModel = mutableListOf<I>()
        for (item in items) {
            val key = domain.matchKey(item)
            val rule = domain.scopeKeys(item).firstNotNullOfOrNull { scope -> rules[scope to key] }
            val signal = domain.signal(item)?.takeIf { it in valid }
            val default = domain.groupDefault(item)?.takeIf { it in valid }
            when {
                rule != null -> out[domain.id(item)] = Verdict(rule.label, ClassificationSource.RULE, confirmed = true, ruleId = rule.rule_id)
                signal != null -> out[domain.id(item)] = Verdict(signal, ClassificationSource.SIGNAL, confirmed = true)
                default != null -> out[domain.id(item)] = Verdict(default, ClassificationSource.RULE, confirmed = true)
                askModel(item) -> forModel += item
            }
        }
        if (suggester != null && forModel.isNotEmpty()) {
            forModel.chunked(BATCH).forEach { batch ->
                val answers = suggester.suggest(domain.modelTask, options, batch.map { domain.id(it) to domain.describe(it) })
                answers.forEach { (id, label) -> if (label in valid) out[id] = Verdict(label, ClassificationSource.MODEL, confirmed = false) }
            }
        }
        return out
    }

    companion object {
        /** Items per model call: its replies are capped at 256 tokens. */
        const val BATCH = 8
    }
}

/** Turns the user's confirmations and corrections into rules, and keeps a record of each. */
class FeedbackLearner(private val dao: ClassificationDao) {

    /**
     * Records that the user chose [chosen] for item [itemId] (what was predicted, by whom, if anything)
     * and, unless [scope] is TRANSACTION, saves it as a rule for [matchKey] under [scopeKey]. Returns
     * the rule's id, or null for a one-off choice.
     */
    suspend fun learn(
        userId: Long,
        domain: String,
        itemId: Long,
        matchKey: String,
        scope: RuleScope,
        scopeKey: String,
        chosen: String,
        predicted: String?,
        predictedSource: ClassificationSource?,
        today: String,
    ): Long? {
        dao.insertFeedback(
            ClassificationFeedbackEntity(
                user_id = userId, domain = domain, item_id = itemId, match_key = matchKey,
                predicted_label = predicted, predicted_source = predictedSource, chosen_label = chosen,
                scope = scope, created_at = today,
            ),
        )
        if (scope == RuleScope.TRANSACTION) return null
        val key = if (scope == RuleScope.PAYEE) "" else scopeKey
        val origin = if (predicted == chosen) RuleOrigin.CONFIRMATION else RuleOrigin.CORRECTION
        val existing = dao.rule(userId, domain, key, matchKey)
        return if (existing != null) {
            dao.updateRule(existing.rule_id, chosen, origin, today)
            existing.rule_id
        } else {
            dao.insertRule(
                LearnedRuleEntity(
                    user_id = userId, domain = domain, scope_key = key, match_key = matchKey, label = chosen,
                    created_from = origin, created_at = today, updated_at = today,
                ),
            )
        }
    }
}
