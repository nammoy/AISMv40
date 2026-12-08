package com.app.aisheildme.namtran.tier3_negotiator.agents.banking

import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestDomain
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
import com.app.aisheildme.namtran.tier2_vault.bankimport.BankTransactionRules
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankingTransactionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.dev.BankingSampleData
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomBankingVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomTaskVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomVaultGateway
import com.app.aisheildme.namtran.tier3_negotiator.TaskUpdate
import com.app.aisheildme.namtran.tier3_negotiator.UserInput
import com.app.aisheildme.namtran.tier3_negotiator.agents.GenericAgent
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.NotPermittedException
import com.app.aisheildme.namtran.tier3_negotiator.config.RealSeed
import com.app.aisheildme.namtran.tier3_negotiator.memory.TaskContext
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CatalogHandlerRegistry
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CurrentUser
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.Orchestrator
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.StepResult
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskEngine
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskScope
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskStore
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.UnsupportedRequestHandler
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyEngine
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyGate
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentKey
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentRouter
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.TestIntents.Banking
import com.app.aisheildme.namtran.tier3_negotiator.router.TestSchema
import com.app.aisheildme.namtran.tier3_negotiator.router.classify
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * The Banking agent (step 2.1: banking.json's workflows run by [GenericAgent] on the compiled
 * [BankingTools]) against a real (in-memory) vault filled by [BankingSampleData].
 * "Now" is Tuesday 1 Dec 2026, 12:00 in New York; the sample data covers the 120 days before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BankingAgentTest {

    private val clock = Clock.fixed(Instant.parse("2026-12-01T17:00:00Z"), ZoneId.of("America/New_York"))
    private lateinit var db: AppDatabase
    private lateinit var agent: GenericAgent
    private lateinit var tools: Map<String, AgentTool>
    private var userId = 0L

    @Before fun setUp() = runTest {
        db = newVaultDb()
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "Lovelace"))
        tools = BankingTools.all(RoomBankingVault(db.commerceDao()), clock)
        agent = GenericAgent(RealSeed.catalog, RealSeed.catalog.agent("BANKING")!!, tools)
    }

    @After fun tearDown() = db.close()

    private suspend fun withSamples() = BankingSampleData(db, clock).add(userId)

    private fun allowAll(intent: IntentKey) = PolicyDecision(
        decision = AiDecision.APPROVE, reason = "test",
        allowed = agent.needs(route(intent)).categories, withheld = emptySet(),
    )

    private fun route(intent: IntentKey, slots: Map<String, String> = emptyMap()) =
        Route(intent.industry, intent.name, slots, confidence = 1f)

    private suspend fun ask(intent: IntentKey, slots: Map<String, String> = emptyMap(), consent: PolicyDecision? = allowAll(intent)): StepResult.Answer {
        val scope = TaskScope("t1", userId, route(intent, slots), TaskContext(), consent)
        return agent.start(scope) as StepResult.Answer
    }

    // ---- Answers ----

    @Test fun balances_list_open_accounts_and_what_is_owed_on_the_card() = runTest {
        withSamples()
        val answer = ask(Banking.ACCOUNT_BALANCE)
        assertEquals(
            "You have 3 open accounts:\n" +
                "• Everyday Checking (checking, Harbor Community Bank (sample)): \$5,081.21\n" +
                "• Rainy Day Savings (savings, Harbor Community Bank (sample)): \$8,506.85\n" +
                "• Cash Back Card (credit card, Harbor Community Bank (sample)): you owe \$97.40\n" +
                "Total in checking and savings: \$13,588.06.\n" +
                "(1 closed account not shown.)",
            answer.text,
        )
        assertEquals("Processed on-device · source: your vault (3 account records)", answer.provenance)
        assertEquals(VaultDomain.BANKING, answer.domain)
        assertEquals(setOf(DataCategory.FINANCE_ACCOUNT_SUMMARY), answer.categories)
    }

    @Test fun spending_defaults_to_the_last_30_days_and_leaves_out_transfers_and_card_payments() = runTest {
        withSamples()
        val text = ask(Banking.SPENDING_SUMMARY).text
        assertEquals(
            "You spent \$2,119.40 in the last 30 days across 15 charges. Top 5:\n" +
                "• Maple Court Apartments (sample): \$1,500.00\n" +
                "• Green Basket Market (sample): \$324.84 (4 charges)\n" +
                "• City Power & Light (sample): \$121.44\n" +
                "• Luigi's Trattoria (sample): \$58.40\n" +
                "• FitLife Gym (sample): \$40.00",
            text,
        )
    }

    @Test fun a_card_autopay_saved_as_a_plain_debit_is_not_spending() = runTest {
        withSamples()
        // As an older import saved Chase checking paying its own card: typed DEBIT, not PAYMENT.
        db.openHelper.writableDatabase.execSQL(
            "UPDATE banking_transaction SET description = 'CHASE CREDIT CRD AUTOPAY PPD ID: 4760039224', merchant_name = NULL, " +
                "transaction_type = 'DEBIT' WHERE merchant_name LIKE 'Luigi%' OR description LIKE 'Luigi%'",
        )
        assertTrue(ask(Banking.SPENDING_SUMMARY).text.startsWith("You spent \$2,061.00 in the last 30 days across 14 charges."))
        assertEquals(BankTransactionType.PAYMENT, BankTransactionRules.type(null, "CHASE CREDIT CRD AUTOPAY PPD ID: 4760039224", -1200.0))
        assertEquals(BankTransactionType.PAYMENT, BankTransactionRules.type("DEBIT", "CHASE CREDIT CRD EPAY", -300.0))
        assertEquals(BankTransactionType.DEBIT, BankTransactionRules.type("DEBIT", "CHASE BANK ATM WITHDRAWAL", -60.0))
    }

    @Test fun spending_follows_the_time_range_slot() = runTest {
        withSamples()
        assertTrue(ask(Banking.SPENDING_SUMMARY, mapOf("time_range" to "last_month")).text.startsWith("You spent \$2,119.40 last month"))
        assertEquals("I found no spending next week in your vault.", ask(Banking.SPENDING_SUMMARY, mapOf("time_range" to "next_week")).text)
    }

    @Test fun subscriptions_are_steady_monthly_charges_only() = runTest {
        withSamples()
        val answer = ask(Banking.LIST_SUBSCRIPTIONS)
        assertEquals(
            "You have 4 recurring charges, about \$1,567.48 a month:\n" +
                "• Maple Court Apartments (sample): \$1,500.00 a month, last charged Nov 16\n" +
                "• FitLife Gym (sample): \$40.00 a month, last charged Nov 26\n" +
                "• Netflix: \$15.49 a month, last charged Nov 18\n" +
                "• Spotify: \$11.99 a month, last charged Nov 23",
            answer.text,
        )
        // The power bill changes too much, groceries and coffee are weekly, pay is money in.
        listOf("City Power", "Green Basket", "Corner Coffee", "Acme").forEach { assertFalse(it, answer.text.contains(it)) }
    }

    @Test fun charges_are_listed_newest_first_with_their_account() = runTest {
        withSamples()
        val lines = ask(Banking.EXPLAIN_CHARGE).text.lines()
        assertEquals("Your 15 charges in the last 30 days, newest first (the latest 10):", lines[0])
        assertEquals("• Nov 30: SQ *BLUEWAVE 8885550134, \$29.99 on Cash Back Card", lines[1])
        assertTrue(lines.contains("• Nov 28: ATM fee, \$3.00 (fee) on Everyday Checking"))
        assertEquals(12, lines.size)
        assertEquals("If you don't recognize one, ask me to dispute it.", lines.last())
    }

    @Test fun disputes_are_not_supported_yet_and_read_nothing() = runTest {
        withSamples()
        val answer = ask(Banking.DISPUTE_CHARGE, consent = null)
        assertTrue(answer.text.startsWith("I can't dispute charges yet."))
        assertEquals(GenericAgent.NO_VAULT_DATA, answer.provenance)
    }

    @Test fun an_empty_vault_says_so() = runTest {
        assertEquals("Your vault has no open bank accounts.", ask(Banking.ACCOUNT_BALANCE).text)
        assertEquals("I found no recurring monthly charges in your vault.", ask(Banking.LIST_SUBSCRIPTIONS).text)
        assertEquals("I found no charges in the last 30 days in your vault.", ask(Banking.EXPLAIN_CHARGE).text)
    }

    // ---- Personal and business ----

    private fun firstAmount(text: String) = Regex("""\$([\d,]+\.\d\d)""").find(text)!!.groupValues[1].replace(",", "").toDouble()

    private suspend fun markCardAsBusiness() {
        val card = db.commerceDao().bankAccounts(userId).single { it.account_type == BankAccountType.CREDIT_CARD && it.closed_date == null }
        db.commerceDao().setAccountUse(card.bank_account_id, BankAccountUse.BUSINESS, "Tran Consulting LLC")
    }

    @Test fun business_spending_is_left_out_unless_asked_and_the_answer_says_so() = runTest {
        withSamples()
        val all = ask(Banking.SPENDING_SUMMARY, mapOf("purpose" to "all")).text
        assertTrue(all, all.startsWith("You spent (personal and business) \$2,119.40 in the last 30 days"))
        markCardAsBusiness()

        val personal = ask(Banking.SPENDING_SUMMARY).text
        val business = ask(Banking.SPENDING_SUMMARY, mapOf("purpose" to "business")).text
        assertTrue(business, business.startsWith("Business spending was "))
        assertEquals(2119.40, firstAmount(personal) + firstAmount(business), 0.001)
        assertTrue(personal, personal.lines().last().startsWith("(Business spending of \$") && personal.endsWith("isn't included; ask about business spending to see it.)"))
        val askedPersonal = ask(Banking.SPENDING_SUMMARY, mapOf("purpose" to "personal")).text
        assertFalse("Asked for personal: nothing to point out", askedPersonal.contains("isn't included"))
        assertEquals("I found no business spending next week in your vault.", ask(Banking.SPENDING_SUMMARY, mapOf("time_range" to "next_week", "purpose" to "business")).text)
    }

    @Test fun accounts_charges_and_subscriptions_show_everything_with_business_marked() = runTest {
        withSamples()
        markCardAsBusiness()
        val accounts = ask(Banking.ACCOUNT_BALANCE).text
        assertTrue(accounts, accounts.contains("• Cash Back Card (credit card, Harbor Community Bank (sample)): you owe \$97.40 · business (Tran Consulting LLC)"))
        assertTrue(accounts, accounts.startsWith("You have 3 open accounts:"))
        val businessOnly = ask(Banking.ACCOUNT_BALANCE, mapOf("purpose" to "business")).text
        assertTrue(businessOnly, businessOnly.startsWith("You have 1 open business account:"))

        val charges = ask(Banking.EXPLAIN_CHARGE).text.lines()
        assertEquals("• Nov 30: SQ *BLUEWAVE 8885550134, \$29.99 on Cash Back Card · business", charges[1])
        assertTrue(charges.any { it.contains("on Everyday Checking") && !it.contains("business") })
    }

    @Test fun a_transactions_own_purpose_wins_over_its_accounts() = runTest {
        withSamples()
        db.openHelper.writableDatabase.execSQL("UPDATE banking_transaction SET purpose = 'BUSINESS' WHERE merchant_name LIKE 'Luigi%' OR description LIKE 'Luigi%'")
        val business = ask(Banking.SPENDING_SUMMARY, mapOf("purpose" to "business")).text
        assertTrue(business, business.startsWith("Business spending was \$58.40 in the last 30 days across 1 charge."))
        assertTrue(ask(Banking.SPENDING_SUMMARY).text.endsWith("(Business spending of \$58.40 isn't included; ask about business spending to see it.)"))
    }

    @Test fun marking_a_transaction_can_carry_to_its_payee_and_wins_over_the_account() = runTest {
        withSamples()
        val dao = db.commerceDao()
        val grocery = dao.bankTransactions(userId, "2000-01-01", "2100-01-01").filter { it.payee.startsWith("Green Basket") }
        assertEquals(4, grocery.size)
        val payee = grocery.first().payee
        assertEquals(4, dao.payeeCount(userId, payee))

        assertEquals(1, dao.setTransactionPurpose(userId, grocery.first().banking_transaction_id, payee, samePayee = false, purpose = BankAccountUse.BUSINESS))
        assertEquals(4, dao.setTransactionPurpose(userId, grocery.first().banking_transaction_id, payee, samePayee = true, purpose = BankAccountUse.BUSINESS))
        assertTrue(ask(Banking.SPENDING_SUMMARY, mapOf("purpose" to "business")).text.startsWith("Business spending was \$324.84 in the last 30 days across 4 charges."))

        // Back to personal on a business account: the user's choice wins over the account's label.
        markCardAsBusiness()
        dao.setTransactionPurpose(userId, grocery.first().banking_transaction_id, payee, samePayee = true, purpose = BankAccountUse.PERSONAL)
        assertFalse(ask(Banking.SPENDING_SUMMARY, mapOf("purpose" to "business")).text.contains("Green Basket"))
        // Someone else's ids are never touched.
        assertEquals(0, dao.setTransactionPurpose(userId + 1, grocery.first().banking_transaction_id, payee, samePayee = true, purpose = BankAccountUse.BUSINESS))
    }

    @Test fun the_rules_read_whose_money_from_the_question() {
        val rules = TestSchema.ruleRouter()
        assertEquals("business", rules.classify("How much did my business spend last month?").slots["purpose"])
        assertEquals("all", rules.classify("What did I spend across business and personal accounts?").slots["purpose"])
        assertEquals("personal", rules.classify("How much was my personal spending this month?").slots["purpose"])
        assertNull(rules.classify("How much did I spend last month?").slots["purpose"])
    }

    // ---- Consent ----

    @Test fun charges_without_the_account_summary_leave_out_account_names() = runTest {
        withSamples()
        val onlyTransactions = PolicyDecision(
            AiDecision.MINIMIZE, "test",
            allowed = setOf(DataCategory.FINANCE_TRANSACTIONS), withheld = setOf(DataCategory.FINANCE_ACCOUNT_SUMMARY),
        )
        val answer = ask(Banking.EXPLAIN_CHARGE, consent = onlyTransactions)
        assertFalse(answer.text, answer.text.contains(" on "))
        assertEquals(setOf(DataCategory.FINANCE_TRANSACTIONS), answer.categories)
    }

    @Test fun a_category_the_policy_did_not_allow_is_never_read() = runTest {
        withSamples()
        try {
            ask(Banking.ACCOUNT_BALANCE, consent = PolicyDecision(AiDecision.APPROVE, "test", setOf(DataCategory.FINANCE_TRANSACTIONS), emptySet()))
            fail("Expected NotPermittedException")
        } catch (e: NotPermittedException) {
            assertEquals(DataCategory.FINANCE_ACCOUNT_SUMMARY, e.category)
        }
        try {
            ask(Banking.SPENDING_SUMMARY, consent = null)
            fail("Expected NotPermittedException")
        } catch (e: NotPermittedException) {
            assertEquals(DataCategory.FINANCE_TRANSACTIONS, e.category)
        }
    }

    @Test fun every_banking_intent_has_a_workflow() {
        val seeded = TestSchema.real.all.filter { it.industry == Banking.ACCOUNT_BALANCE.industry }.map { it.key }.toSet()
        assertEquals(seeded, Banking.run { setOf(SPENDING_SUMMARY, ACCOUNT_BALANCE, LIST_SUBSCRIPTIONS, EXPLAIN_CHARGE, DISPUTE_CHARGE) })
        for (key in seeded) {
            val intent = RealSeed.catalog.intent("BANKING.${key.name}")!!
            assertTrue(key.name, intent.workflowCode in RealSeed.catalog.workflows)
        }
    }

    @Test fun no_tool_reads_account_numbers() {
        val categories = RealSeed.catalog.tools.filter { it.code.startsWith("vault.banking.") }.flatMap { it.dataCategories }
        assertFalse(DataCategory.FINANCE_ACCOUNT_NUMBERS.code in categories)
        assertEquals(4, RealSeed.catalog.tools.count { it.code.startsWith("vault.banking.") })
    }

    // ---- End to end through the orchestrator ----

    @Test fun orchestrator_answers_spending_from_the_vault_with_one_audit_row() = runTest {
        withSamples()
        val store = TaskStore(RoomTaskVault(db.negotiatorTaskDao()))
        val rules = TestSchema.ruleRouter()
        val orchestrator = Orchestrator(
            engine = TaskEngine(store),
            store = store,
            router = IntentRouter { rules.classify(it) },
            handlers = CatalogHandlerRegistry({ RealSeed.catalog }, tools, emptyMap(), UnsupportedRequestHandler()),
            gate = PolicyGate(RoomVaultGateway(db.coreDao()), PolicyEngine()),
            currentUser = CurrentUser { userId },
        )

        val done = orchestrator.submit(UserInput("How much did I spend last month?")).toList().last() as TaskUpdate.Completed
        assertTrue(done.answer, done.answer.startsWith("You spent \$2,119.40 last month"))
        assertEquals("Processed on-device · source: your vault (15 transaction records)", done.provenance)

        val audit = db.coreDao().aiRequests(userId).single()
        assertEquals(AiRequestDomain.BANKING, audit.request_domain)
        assertEquals("finance.transactions", audit.requested_data)
        assertEquals(AiDecision.APPROVE, audit.ai_decision)
    }

    // ---- Sample data ----

    @Test fun sample_data_is_added_once_and_removed_without_touching_real_accounts() = runTest {
        val commerce = db.commerceDao()
        val bank = db.coreDao().organizationId("Real Bank", OrganizationType.BANK)
        val real = commerce.insertBankAccount(
            BankAccountEntity(user_id = userId, organization_id = bank, account_type = BankAccountType.CHECKING, masked_account_number = "****1234"),
        )
        commerce.insertBankTransaction(
            BankingTransactionEntity(bank_account_id = real, transaction_date = "2026-11-20", transaction_type = BankTransactionType.CREDIT, description = "Deposit", amount = 100.0),
        )
        val samples = BankingSampleData(db, clock)

        assertEquals("4 bank accounts, 41 transactions", samples.add(userId).toString())
        assertTrue(samples.hasSampleData(userId))
        assertNull("Adding twice does nothing", samples.add(userId))

        samples.remove(userId)
        assertFalse(samples.hasSampleData(userId))
        val left = commerce.bankAccounts(userId)
        assertEquals(listOf(real), left.map { it.bank_account_id })
        assertEquals(100.0, left.single().balance, 0.0)
        assertEquals(1, commerce.bankTransactions(userId, "2026-01-01", "2027-01-01").size)
    }
}
