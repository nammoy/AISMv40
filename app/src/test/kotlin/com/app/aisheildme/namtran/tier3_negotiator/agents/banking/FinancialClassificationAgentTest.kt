package com.app.aisheildme.namtran.tier3_negotiator.agents.banking

import com.app.aisheildme.namtran.tier2_vault.bankimport.BankTransactionRules
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankingTransactionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CategoryKind
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClassifiableTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClassificationSource
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RuleOrigin
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RuleScope
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.TxnCategories
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.TxnCategoryEntity
import com.app.aisheildme.namtran.tier3_negotiator.learning.LabelOption
import com.app.aisheildme.namtran.tier3_negotiator.learning.LabelSuggester
import com.app.aisheildme.namtran.tier3_negotiator.learning.NanoLabelSuggester
import com.app.aisheildme.namtran.tier3_negotiator.llm.FakeLlm
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmResult
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** The Financial Classification Agent and the learning framework, on made-up transactions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FinancialClassificationAgentTest {

    private lateinit var db: AppDatabase
    private var userId = 0L
    private var checking = 0L
    private var card = 0L

    /** Answers with a fixed category name per payee, and records what it was asked. */
    private class ScriptedSuggester(private val answers: Map<String, String>) : LabelSuggester {
        val asked = mutableListOf<String>()
        override suspend fun suggest(task: String, options: List<LabelOption>, items: List<Pair<Long, String>>): Map<Long, String> {
            asked += items.map { it.second }
            return items.mapNotNull { (id, line) ->
                val name = answers.entries.firstOrNull { line.contains(it.key) }?.value ?: return@mapNotNull null
                options.firstOrNull { it.name == name }?.let { id to it.key }
            }.toMap()
        }
    }

    private val nano = ScriptedSuggester(mapOf("GREEN BASKET" to "Personal Expense", "CLOUD DESK" to "Business Expense", "MYSTERY" to "Banana"))
    private fun agent(s: LabelSuggester? = nano) = FinancialClassificationAgent(db, s) { LocalDate.parse("2026-12-10") }

    @Before fun setUp() = runTest {
        db = newVaultDb()
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "Lovelace"))
        val bank = db.coreDao().organizationId("Demo Bank", OrganizationType.BANK)
        checking = db.commerceDao().insertBankAccount(BankAccountEntity(user_id = userId, organization_id = bank, account_type = BankAccountType.CHECKING, masked_account_number = "****1111"))
        card = db.commerceDao().insertBankAccount(BankAccountEntity(user_id = userId, organization_id = bank, account_type = BankAccountType.CREDIT_CARD, masked_account_number = "****2222"))
        txn(card, "2026-11-03", -82.10, "GREEN BASKET 0042")
        txn(card, "2026-11-10", -49.00, "CLOUD DESK SUBSCRIPTION")
        txn(card, "2026-11-12", -12.00, "MYSTERY SHOP")
        txn(card, "2026-11-20", 140.00, "AUTOMATIC PAYMENT - THANK")
        txn(checking, "2026-11-23", -140.00, "CHASE CREDIT CRD AUTOPAY")
        txn(checking, "2026-11-15", 2500.00, "ACME CORP PAYROLL")
        txn(checking, "2026-11-30", 0.02, "INTEREST PAYMENT", BankTransactionType.INTEREST)
    }

    @After fun tearDown() = db.close()

    private suspend fun txn(account: Long, date: String, amount: Double, text: String, type: BankTransactionType = BankTransactionRules.type(null, text, amount)) =
        db.commerceDao().insertBankTransaction(
            BankingTransactionEntity(bank_account_id = account, transaction_date = date, transaction_type = type, description = text, amount = amount, external_transaction_id = "t:$date:$text"),
        )

    private suspend fun rows() = db.classificationDao().classifiable(userId).associateBy { it.description }
    private fun ClassifiableTransaction.state() = Triple(category_id, category_source, category_confirmed)

    @Test fun signals_settle_transfers_and_income_and_nano_only_suggests_the_rest() = runTest {
        val s = agent().classify(userId)
        val r = rows()
        val transfer = Triple(TxnCategories.TRANSFER, ClassificationSource.SIGNAL, true)
        assertEquals("Both sides of a card payment are transfers", transfer, r.getValue("AUTOMATIC PAYMENT - THANK").state())
        assertEquals(transfer, r.getValue("CHASE CREDIT CRD AUTOPAY").state())
        assertEquals(Triple(TxnCategories.INCOME, ClassificationSource.SIGNAL, true), r.getValue("ACME CORP PAYROLL").state())
        assertEquals(Triple(TxnCategories.INCOME, ClassificationSource.SIGNAL, true), r.getValue("INTEREST PAYMENT").state())

        assertEquals("Nano's answer is a suggestion, not settled", Triple(TxnCategories.PERSONAL_EXPENSE, ClassificationSource.MODEL, false), r.getValue("GREEN BASKET 0042").state())
        assertEquals(Triple(TxnCategories.BUSINESS_EXPENSE, ClassificationSource.MODEL, false), r.getValue("CLOUD DESK SUBSCRIPTION").state())
        assertNull("A name not on the list is dropped", r.getValue("MYSTERY SHOP").category_id)
        assertEquals("Signals never go to the model", 3, nano.asked.size)
        assertEquals(Triple(4, 2, 1), Triple(s.settled, s.suggested, s.unclassified))

        // A second run asks Nano only about the one it couldn't answer, not what it already suggested.
        agent().classify(userId)
        assertEquals(listOf("money out, credit card: \"MYSTERY SHOP\""), nano.asked.drop(3))
    }

    @Test fun without_nano_nothing_is_guessed_and_rules_and_signals_still_work() = runTest {
        val s = agent(null).classify(userId)
        assertEquals(Triple(4, 0, 3), Triple(s.settled, s.suggested, s.unclassified))
    }

    @Test fun a_correction_for_the_payee_learns_a_rule_that_classifies_new_transactions() = runTest {
        agent().classify(userId)
        val grocery = rows().getValue("GREEN BASKET 0042")
        txn(card, "2026-11-17", -40.00, "GREEN BASKET 0042")
        val n = agent().choose(userId, grocery.banking_transaction_id, TxnCategories.BUSINESS_EXPENSE, RuleScope.PAYEE)
        assertEquals("Its other transaction too", 2, n)

        val rule = db.classificationDao().rules(userId, TxnCategories.DOMAIN).single()
        assertEquals(Triple("GREEN BASKET 0042", "", RuleOrigin.CORRECTION), Triple(rule.match_key, rule.scope_key, rule.created_from))
        val fb = db.classificationDao().feedbackStats(userId, TxnCategories.DOMAIN).single()
        assertEquals("Nano was wrong once", Triple(ClassificationSource.MODEL, 1, 0), Triple(fb.source, fb.total, fb.agreed))

        // A later import from that payee follows the rule, settled, without Nano.
        txn(card, "2026-12-01", -55.00, "GREEN BASKET 0042")
        agent().classify(userId)
        val later = db.classificationDao().classifiable(userId).single { it.transaction_date == "2026-12-01" }
        assertEquals(Triple(TxnCategories.BUSINESS_EXPENSE, ClassificationSource.RULE, true), later.state())
        assertEquals(1, db.classificationDao().rules(userId, TxnCategories.DOMAIN).single().hits)
        // The spending columns the Banking agent reads follow a settled category.
        assertTrue(db.commerceDao().bankTransactions(userId, "2026-12-01", "2026-12-02").single().let { BankTransactionRules.isSpending(it) && it.purpose.name == "BUSINESS" })
    }

    @Test fun an_account_rule_beats_a_payee_rule_and_a_one_off_choice_beats_both() = runTest {
        txn(checking, "2026-11-05", -30.00, "GREEN BASKET 0042")
        agent().classify(userId)
        val onCard = rows().values.first { it.description == "GREEN BASKET 0042" && it.bank_account_id == card }
        val onChecking = db.classificationDao().classifiable(userId).first { it.description == "GREEN BASKET 0042" && it.bank_account_id == checking }
        agent().choose(userId, onCard.banking_transaction_id, TxnCategories.PERSONAL_EXPENSE, RuleScope.PAYEE)
        agent().choose(userId, onChecking.banking_transaction_id, TxnCategories.BUSINESS_EXPENSE, RuleScope.ACCOUNT_PAYEE)

        txn(card, "2026-12-02", -10.00, "GREEN BASKET 0042")
        txn(checking, "2026-12-02", -20.00, "GREEN BASKET 0042")
        agent().classify(userId)
        val new = db.classificationDao().classifiable(userId).filter { it.transaction_date == "2026-12-02" }.associateBy { it.bank_account_id }
        assertEquals(TxnCategories.PERSONAL_EXPENSE, new.getValue(card).category_id)
        assertEquals("This account's rule wins", TxnCategories.BUSINESS_EXPENSE, new.getValue(checking).category_id)

        // One transaction set by hand keeps it when rules run again.
        val one = new.getValue(card)
        agent().choose(userId, one.banking_transaction_id, TxnCategories.OTHER, RuleScope.TRANSACTION)
        agent().classify(userId)
        assertEquals(TxnCategories.OTHER, db.classificationDao().classifiable(userId).single { it.banking_transaction_id == one.banking_transaction_id }.category_id)
    }

    @Test fun confirming_a_suggestion_settles_it_and_counts_as_nano_agreeing() = runTest {
        agent().classify(userId)
        val desk = rows().getValue("CLOUD DESK SUBSCRIPTION")
        assertEquals(1, agent().confirm(userId, desk.banking_transaction_id, RuleScope.PAYEE))
        assertEquals(Triple(TxnCategories.BUSINESS_EXPENSE, ClassificationSource.USER, true), rows().getValue("CLOUD DESK SUBSCRIPTION").state())
        assertEquals(RuleOrigin.CONFIRMATION, db.classificationDao().rules(userId, TxnCategories.DOMAIN).single().created_from)
        assertEquals(1, db.classificationDao().feedbackStats(userId, TxnCategories.DOMAIN).single().agreed)
    }

    @Test fun a_user_subcategory_can_be_chosen_and_counts_as_its_kind() = runTest {
        val groceries = db.classificationDao().insertCategory(TxnCategoryEntity(user_id = userId, parent_id = TxnCategories.PERSONAL_EXPENSE, name = "Groceries", kind = CategoryKind.PERSONAL_EXPENSE))
        agent().classify(userId)
        val g = rows().getValue("GREEN BASKET 0042")
        agent().choose(userId, g.banking_transaction_id, groceries, RuleScope.PAYEE)
        assertEquals(groceries, rows().getValue("GREEN BASKET 0042").category_id)
        assertTrue(BankTransactionRules.isSpending(db.commerceDao().bankTransactions(userId, "2026-11-03", "2026-11-04").single()))
        // Someone else's category or transaction is refused.
        val other = db.coreDao().insertUser(IndividualUserEntity(first_name = "Grace", last_name = "Hopper"))
        assertEquals(0, agent().choose(other, g.banking_transaction_id, TxnCategories.OTHER, RuleScope.PAYEE))
        assertEquals(0, agent().choose(userId, g.banking_transaction_id, 9999, RuleScope.PAYEE))
    }

    @Test fun a_business_card_makes_its_purchases_business_expenses_and_back() = runTest {
        // Earlier: the grocer marked personal everywhere, and one card purchase marked personal by hand.
        agent().classify(userId)
        val grocery = rows().getValue("GREEN BASKET 0042")
        agent().choose(userId, grocery.banking_transaction_id, TxnCategories.PERSONAL_EXPENSE, RuleScope.PAYEE)
        txn(checking, "2026-11-06", -25.00, "GREEN BASKET 0042")

        assertTrue(agent().setAccountUse(userId, card, BankAccountUse.BUSINESS, " Demo Consulting "))
        val r = db.classificationDao().classifiable(userId)
        val onCard = r.filter { it.bank_account_id == card }.associateBy { it.description }
        val business = Triple(TxnCategories.BUSINESS_EXPENSE, ClassificationSource.RULE, true)
        assertEquals("The account wins over the payee-wide choice", business, onCard.getValue("GREEN BASKET 0042").state())
        assertEquals("Even what Nano couldn't name", business, onCard.getValue("MYSTERY SHOP").state())
        assertEquals("A card payment is still a transfer", TxnCategories.TRANSFER, onCard.getValue("AUTOMATIC PAYMENT - THANK").category_id)
        assertEquals("The checking purchase keeps the payee rule", TxnCategories.PERSONAL_EXPENSE, r.single { it.bank_account_id == checking && it.payee == "GREEN BASKET 0042" }.category_id)
        assertEquals("Demo Consulting", db.commerceDao().bankAccounts(userId).single { it.bank_account_id == card }.business_name)
        assertEquals("BUSINESS", db.commerceDao().bankTransactions(userId, "2026-11-03", "2026-11-04").single().purpose.name)

        // On the business card, "this payee" means on this card: a rule for the card only.
        agent().choose(userId, onCard.getValue("MYSTERY SHOP").banking_transaction_id, TxnCategories.PERSONAL_EXPENSE, RuleScope.PAYEE)
        txn(card, "2026-12-03", -9.00, "MYSTERY SHOP")
        txn(checking, "2026-12-03", -7.00, "MYSTERY SHOP")
        agent(null).classify(userId)
        val dec = db.classificationDao().classifiable(userId).filter { it.transaction_date == "2026-12-03" }.associateBy { it.bank_account_id }
        assertEquals(TxnCategories.PERSONAL_EXPENSE, dec.getValue(card).category_id)
        assertNull("Not a rule for the personal accounts", dec.getValue(checking).category_id)

        // Back to personal: the account's business labels are lifted and open for review again.
        assertTrue(agent(null).setAccountUse(userId, card, BankAccountUse.PERSONAL, "ignored"))
        val back = db.classificationDao().classifiable(userId).filter { it.bank_account_id == card }.associateBy { it.description }
        assertEquals("The payee-wide rule applies again", TxnCategories.PERSONAL_EXPENSE, back.getValue("GREEN BASKET 0042").category_id)
        assertNull(back.getValue("CLOUD DESK SUBSCRIPTION").category_id)
        assertNull(db.commerceDao().bankAccounts(userId).single { it.bank_account_id == card }.business_name)
        assertFalse("Someone else's account is refused", agent().setAccountUse(userId + 99, card, BankAccountUse.BUSINESS, null))
    }

    @Test fun a_loan_payment_from_a_business_account_is_a_transfer_but_loan_interest_is_an_expense() = runTest {
        val bank = db.coreDao().organizationId("Demo Bank", OrganizationType.BANK)
        val loan = db.commerceDao().insertBankAccount(BankAccountEntity(user_id = userId, organization_id = bank, account_type = BankAccountType.LOAN, masked_account_number = "****3333"))
        // Saved as a plain debit (imported before the wording was known): the description still decides.
        txn(checking, "2026-11-25", -412.50, "AUTO LOAN PMT 0099", BankTransactionType.DEBIT)
        txn(checking, "2026-11-26", -300.00, "DEMO MORTGAGE PAYMENT", BankTransactionRules.type("LOAN_PMT", "DEMO MORTGAGE", -300.00))
        txn(loan, "2026-11-25", 412.50, "PAYMENT RECEIVED")
        txn(loan, "2026-11-30", -38.20, "INTEREST CHARGE", BankTransactionType.DEBIT)
        agent(null).setAccountUse(userId, checking, BankAccountUse.BUSINESS, null)
        agent(null).setAccountUse(userId, loan, BankAccountUse.BUSINESS, null)

        val r = db.classificationDao().classifiable(userId).associateBy { it.description }
        assertEquals(TxnCategories.TRANSFER, r.getValue("AUTO LOAN PMT 0099").category_id)
        assertEquals(TxnCategories.TRANSFER, r.getValue("DEMO MORTGAGE PAYMENT").category_id)
        assertEquals(TxnCategories.TRANSFER, r.getValue("PAYMENT RECEIVED").category_id)
        assertEquals("The loan's interest is the business's cost", TxnCategories.BUSINESS_EXPENSE, r.getValue("INTEREST CHARGE").category_id)
        assertFalse(BankTransactionRules.isSpending(db.commerceDao().bankTransactions(userId, "2026-11-25", "2026-11-26").single { it.amount < 0 }))
    }

    @Test fun classifying_also_finds_recurring_payments_per_account_and_payee() = runTest {
        listOf("2026-09-12", "2026-10-12", "2026-11-12").forEach { txn(card, it, -15.99, "STREAMFLIX 8800123456") }
        listOf("2026-09-28", "2026-10-29", "2026-11-28").forEach { txn(checking, it, -15.99, "STREAMFLIX 8800123456") }
        agent(null).classify(userId)

        val found = db.classificationDao().recurring(userId)
        assertEquals("One per account; the reference number doesn't split the payee", listOf(card, checking).sorted(), found.map { it.bank_account_id }.sorted())
        val onCard = found.single { it.bank_account_id == card }
        assertEquals("STREAMFLIX", onCard.payee_key)
        assertEquals("2026-12-12", onCard.next_expected)
        assertTrue(onCard.active)
        assertTrue("Single purchases aren't recurring", found.none { it.payee_key.startsWith("GREEN BASKET") })

        // Rebuilt each time: an import undone takes its pattern with it.
        db.openHelper.writableDatabase.execSQL("DELETE FROM banking_transaction WHERE bank_account_id = $checking AND description LIKE 'STREAMFLIX%'")
        agent(null).classify(userId)
        assertEquals(listOf(card), db.classificationDao().recurring(userId).map { it.bank_account_id })
    }

    @Test fun the_merchant_list_counts_each_payee() = runTest {
        agent(null).classify(userId)
        val m = db.classificationDao().merchants(userId).associateBy { it.payee_key }
        assertEquals(7, m.size)
        assertEquals("2026-11-03", m.getValue("GREEN BASKET 0042").first_seen)
    }

    @Test fun nanos_reply_is_read_strictly() = runTest {
        val options = FinancialClassificationAgent.options(db.classificationDao().categories(userId))
        val items = listOf(10L to "a", 11L to "b", 12L to "c", 13L to "d")
        val parsed = NanoLabelSuggester.parse(
            "Sure! ```json\n{\"1\": \"Personal Expense\", \"2\": \"business expense\", \"3\": \"Pets\", \"9\": \"Income\", \"x\": \"Income\"}\n```",
            options, items,
        )
        assertEquals(mapOf(10L to "1", 11L to "2"), parsed)

        val llm = FakeLlm(FakeLlm.text("{\"1\": \"Transfer\"}"))
        assertEquals(mapOf(10L to "4"), NanoLabelSuggester(llm, 1000).suggest("task", options, items.take(1)))
        assertTrue("No amounts or account numbers in the prompt", llm.prompts.single().let { "Transactions:" in it && "Categories:" in it })
        assertTrue(NanoLabelSuggester(FakeLlm(LlmResult.Error("busy")), 1000).suggest("task", options, items).isEmpty())
        assertFalse(BankingClassificationDomain.describe(db.classificationDao().classifiable(userId).first()).contains("1111"))
    }
}
