package com.app.aisheildme.namtran.tier2_vault.bankimport

import com.app.aisheildme.namtran.tier1_ui.feature.bankimport.BankFileIds
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomBankingVault
import com.app.aisheildme.namtran.tier3_negotiator.agents.GenericAgent
import com.app.aisheildme.namtran.tier3_negotiator.agents.banking.BankingTools
import com.app.aisheildme.namtran.tier3_negotiator.config.RealSeed
import com.app.aisheildme.namtran.tier3_negotiator.memory.TaskContext
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.StepResult
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskScope
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentKey
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.TestIntents.Banking
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ImportTargetRow
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvAccount
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFileReader
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvLayoutStore
import com.app.aisheildme.namtran.tier4_vendor.ofx.BankFileException
import com.app.aisheildme.namtran.tier4_vendor.ofx.OfxFileReader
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * Bank file import: the OFX reader on both syntaxes (made-up files in test resources/ofx), then the
 * importer against a real (in-memory) vault, then the Banking agent answering from what was imported.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BankFileImportTest {

    private val clock = Clock.fixed(Instant.parse("2026-12-01T17:00:00Z"), ZoneId.of("America/New_York"))
    private lateinit var db: AppDatabase
    private var userId = 0L

    private fun file(name: String) = javaClass.getResource("/ofx/$name")!!.readBytes()
    private val bank by lazy { OfxFileReader().read(file("demo-bank.qfx"), "demo-bank.qfx") }
    private val brokerage by lazy { OfxFileReader().read(file("demo-brokerage.ofx"), "demo-brokerage.ofx") }

    @Before fun setUp() = runTest {
        db = newVaultDb()
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "Lovelace"))
    }

    @After fun tearDown() = db.close()

    private suspend fun import(
        draft: BankImportDraft,
        keep: Set<String> = draft.accountKeys.toSet(),
        bankName: String = draft.institution!!,
        skip: Set<TransactionKey> = emptySet(),
        sameAs: Map<TransactionKey, Long> = emptyMap(),
        business: Map<String, String> = emptyMap(),
    ) = BankFileImporter(db).import(userId, draft, keep, bankName, skip, sameAs, business)

    // ---- Reading ----

    @Test fun reads_an_ofx_1_sgml_file_with_a_checking_account_and_a_card() {
        assertEquals("Harbor Community Bank", bank.institution)
        assertEquals("OFX 1.x (SGML)", bank.format)
        assertEquals(listOf("Checking ****6789", "Credit card ****4321"), bank.accounts.map { it.label })

        val checking = bank.accounts[0]
        assertEquals(6, checking.transactions.size)
        assertEquals(5081.21, checking.balance!!, 0.0)
        assertEquals("2026-11-30", checking.balanceAsOf)
        assertEquals("2026-11-01" to "2026-11-30", checking.startDate to checking.endDate)
        val byId = checking.transactions.associateBy { it.externalId }
        assertEquals(BankTransactionType.CREDIT, byId.getValue("CHK-1001").type)
        assertEquals("2026-11-16", byId.getValue("CHK-1001").date)
        assertEquals("MAPLE COURT APTS · RENT NOV", byId.getValue("CHK-1002").description)
        assertEquals("MAPLE COURT APTS", byId.getValue("CHK-1002").merchant)
        assertEquals(BankTransactionType.PAYMENT, byId.getValue("CHK-1003").type)
        assertEquals(BankTransactionType.TRANSFER, byId.getValue("CHK-1004").type)
        assertEquals(BankTransactionType.FEE, byId.getValue("CHK-1005").type)
        val noId = checking.transactions.single { it.externalId.startsWith("gen:") }
        assertEquals("GREEN BASKET MARKT & DELI", noId.merchant)
        assertEquals(-86.12, noId.amount, 0.0)

        val card = bank.accounts[1]
        assertEquals(BankAccountType.CREDIT_CARD, card.type)
        assertEquals(-97.40, card.balance!!, 0.0)
        assertEquals(BankTransactionType.PAYMENT, card.transactions.single { it.amount > 0 }.type)
    }

    @Test fun reads_an_ofx_2_xml_file_with_an_investment_and_a_money_market_account() {
        assertEquals("Lakeside Brokerage", brokerage.institution)
        assertEquals("OFX 2.x (XML)", brokerage.format)
        val investment = brokerage.accounts.single { it.type == BankAccountType.INVESTMENT }
        val savings = brokerage.accounts.single { it.type != BankAccountType.INVESTMENT }
        assertEquals("Investment ****5432", investment.label)
        assertEquals(listOf(BankTransactionType.INTEREST, BankTransactionType.CREDIT), investment.transactions.map { it.type })
        assertEquals("Value is cash plus holdings", 2067.34, investment.balance!!, 0.001)
        assertEquals(mapOf("investment holdings" to 1, "investment trades" to 1), brokerage.skipped)
        assertEquals(BankAccountType.SAVINGS, savings.type)
        assertEquals("INTEREST PAID", savings.transactions.single().description)
    }

    @Test fun the_same_file_gives_the_same_made_up_ids() {
        val again = OfxFileReader().read(file("demo-bank.qfx"))
        assertEquals(bank.accounts[0].transactions.map { it.externalId }, again.accounts[0].transactions.map { it.externalId })
    }

    @Test fun the_bank_name_comes_from_the_file_name_when_the_file_gives_only_a_code() {
        val coded = String(file("demo-bank.qfx")).replace("<ORG>Harbor Community Bank", "<ORG>B1")
        assertEquals("Harbor", OfxFileReader().read(coded.toByteArray(), "Harbor1234_Activity_20261201.QFX").institution)
        assertNull(OfxFileReader().read(coded.toByteArray(), "export.qfx").institution)
    }

    @Test fun a_file_that_is_not_ofx_is_refused_with_a_plain_reason() {
        try {
            OfxFileReader().read("Date,Description,Amount\n11/30/2026,NETFLIX,-15.49\n".toByteArray(), "activity.csv")
            fail("Expected BankFileException")
        } catch (e: BankFileException) {
            assertTrue(e.message!!, e.message!!.startsWith("\"activity.csv\" isn't an OFX bank file."))
        }
        try {
            OfxFileReader().read("<OFX><SIGNONMSGSRSV1><SONRS><STATUS><CODE>15500<SEVERITY>ERROR<MESSAGE>Sign-on invalid</STATUS></SONRS></SIGNONMSGSRSV1></OFX>".toByteArray())
            fail("Expected BankFileException")
        } catch (e: BankFileException) {
            assertTrue(e.message!!, e.message!!.endsWith("The file says: Sign-on invalid."))
        }
    }

    // ---- Saving ----

    @Test fun import_saves_the_accounts_with_the_banks_balances_and_only_the_last_4_digits() = runTest {
        val result = import(bank)
        assertEquals("10 transactions added (2 new accounts)", result.toString())
        assertEquals(2, result.balancesMatched)

        val accounts = db.commerceDao().bankAccounts(userId)
        assertEquals(listOf("Checking ****6789" to 5081.21, "Credit card ****4321" to -97.40), accounts.map { it.account_name to Math.round(it.balance * 100) / 100.0 })
        assertTrue(accounts.all { it.institution == "Harbor Community Bank" })

        val rows = db.commerceDao().bankTransactions(userId, "2000-01-01", "2100-01-01")
        val adjustment = rows.single { it.description == BankFileImporter.ADJUSTMENT_DESCRIPTION && it.account_type == BankAccountType.CHECKING }
        assertEquals("2026-11-15", adjustment.transaction_date)
        assertEquals(BankTransactionType.TRANSFER, adjustment.transaction_type)
        val numbers = mutableListOf<String>()
        db.openHelper.readableDatabase.query("SELECT masked_account_number FROM bank_account ORDER BY bank_account_id").use { c -> while (c.moveToNext()) numbers += c.getString(0) }
        assertEquals("Only the last 4 digits are stored", listOf("****6789", "****4321"), numbers)
    }

    @Test fun importing_again_or_an_overlapping_file_adds_nothing_twice() = runTest {
        import(bank)
        val again = import(bank)
        assertEquals(0, again.transactions)
        assertEquals(10, again.alreadyInVault)
        assertEquals(2, again.accountsUpdated)
        assertEquals(5081.21, db.commerceDao().bankAccounts(userId).first().balance, 0.001)
        assertEquals(12, db.commerceDao().bankTransactions(userId, "2000-01-01", "2100-01-01").size) // 10 + 2 adjustments
    }

    @Test fun only_the_kept_accounts_are_saved() = runTest {
        import(bank, keep = setOf(bank.accounts[1].key))
        assertEquals(listOf(BankAccountType.CREDIT_CARD), db.commerceDao().bankAccounts(userId).map { it.account_type })
    }

    @Test fun an_older_file_adds_its_history_but_keeps_todays_balance() = runTest {
        import(bank)
        val checking = bank.accounts[0]
        val october = bank.copy(
            accounts = listOf(
                checking.copy(
                    transactions = listOf(ImportedBankTransaction("CHK-0901", "2026-10-16", BankTransactionType.DEBIT, "MAPLE COURT APTS", -1500.0, "MAPLE COURT APTS")),
                    balance = 6581.21, balanceAsOf = "2026-10-31", startDate = "2026-10-01", endDate = "2026-10-31",
                ),
            ),
        )
        val result = import(october)
        assertEquals(1, result.transactions)
        assertEquals(0, result.balancesMatched)
        assertEquals(5081.21, db.commerceDao().bankAccounts(userId).first().balance, 0.001)
        val adjustment = db.commerceDao().bankTransactions(userId, "2000-01-01", "2100-01-01").single { it.description == BankFileImporter.ADJUSTMENT_DESCRIPTION && it.account_type == BankAccountType.CHECKING }
        assertEquals("2026-10-15", adjustment.transaction_date)
    }

    @Test fun an_investment_account_is_saved_at_its_total_value() = runTest {
        import(brokerage)
        val accounts = db.commerceDao().bankAccounts(userId).associate { it.account_type to Math.round(it.balance * 100) / 100.0 }
        assertEquals(mapOf(BankAccountType.INVESTMENT to 2067.34, BankAccountType.SAVINGS to 8506.85), accounts)
    }

    @Test fun a_name_typed_on_the_review_screen_is_used_for_the_bank() = runTest {
        import(bank, bankName = "  Harbor Bank  ")
        assertEquals(setOf("Harbor Bank"), db.commerceDao().bankAccounts(userId).map { it.institution }.toSet())
    }

    @Test fun the_banking_screen_lists_one_accounts_transactions_newest_first_for_its_owner_only() = runTest {
        import(bank)
        val card = db.commerceDao().bankAccounts(userId).single { it.account_type == BankAccountType.CREDIT_CARD }
        val rows = db.commerceDao().accountTransactions(userId, card.bank_account_id, limit = 3)
        assertEquals(listOf("SQ *BLUEWAVE", "SPOTIFY USA", "PAYMENT THANK YOU"), rows.map { it.description })
        assertTrue(rows.all { it.bank_account_id == card.bank_account_id })
        val stranger = db.coreDao().insertUser(IndividualUserEntity(first_name = "Eve", last_name = "Other"))
        assertEquals(emptyList<Any>(), db.commerceDao().accountTransactions(stranger, card.bank_account_id, limit = 10))
    }

    // ---- Possible duplicates (new by ID, but like a transaction already in the vault) ----

    private val card get() = bank.accounts[1]

    /** The card account with only [transactions] and no balance. */
    private fun cardFile(vararg transactions: ImportedBankTransaction) =
        bank.copy(accounts = listOf(card.copy(transactions = transactions.toList(), balance = null, balanceAsOf = null)))

    private fun charge(id: String, date: String, name: String, amount: Double) =
        ImportedBankTransaction(id, date, BankTransactionType.DEBIT, name, amount, name)

    private suspend fun duplicates(draft: BankImportDraft) = BankFileImporter(db).possibleDuplicates(userId, draft)

    @Test fun nothing_is_flagged_before_the_first_import_or_when_the_same_file_comes_again() = runTest {
        assertEquals(emptyList<PossibleDuplicate>(), duplicates(bank))
        import(bank)
        assertEquals(emptyList<PossibleDuplicate>(), duplicates(bank))
    }

    @Test fun a_bank_that_reissues_its_ids_has_every_transaction_flagged_and_skipping_them_keeps_the_balance() = runTest {
        import(bank)
        val checking = bank.accounts[0]
        val reissued = bank.copy(accounts = listOf(checking.copy(transactions = checking.transactions.map { it.copy(externalId = "NEW-" + it.externalId) })))

        val flagged = duplicates(reissued)
        assertEquals(6, flagged.size)
        assertEquals(checking.transactions.map { it.date }.sorted(), flagged.map { it.existingDate }.sorted())

        val result = import(reissued, skip = flagged.mapTo(HashSet()) { it.key })
        assertEquals(0, result.transactions)
        assertEquals(6, result.skippedAsDuplicates)
        assertEquals(5081.21, db.commerceDao().bankAccounts(userId).first().balance, 0.001)
    }

    @Test fun a_posted_charge_with_a_new_id_a_few_days_later_is_flagged() = runTest {
        import(bank) // SQ *BLUEWAVE -29.99 on 2026-11-30
        val posted = charge("CC-POSTED-1", "2026-12-02", "SQ *BLUEWAVE COFFEE ROASTERS", -29.99)
        val flagged = duplicates(cardFile(posted)).single()
        assertEquals(TransactionKey(card.key, "CC-POSTED-1"), flagged.key)
        assertEquals("2026-11-30" to "SQ *BLUEWAVE", flagged.existingDate to flagged.existingDescription)
    }

    @Test fun a_different_amount_payee_or_a_date_too_far_away_is_not_flagged() = runTest {
        import(bank)
        val file = cardFile(
            charge("X1", "2026-11-30", "SQ *BLUEWAVE", -30.00),       // other amount
            charge("X2", "2026-11-30", "SHELL OIL 5551", -29.99),     // other payee
            charge("X3", "2026-12-04", "SQ *BLUEWAVE", -29.99),       // 4 days later
        )
        assertEquals(emptyList<PossibleDuplicate>(), duplicates(file))
    }

    @Test fun two_identical_charges_against_one_in_the_vault_flag_only_one() = runTest {
        import(bank) // one NETFLIX.COM -15.49 on 2026-11-13
        val file = cardFile(
            charge("N1", "2026-11-13", "Netflix.com 866-579-7172 CA", -15.49),
            charge("N2", "2026-11-13", "Netflix.com 866-579-7172 CA", -15.49),
        )
        assertEquals(1, duplicates(file).size)
    }

    @Test fun a_flagged_transaction_the_user_ticks_is_saved() = runTest {
        import(bank)
        val file = cardFile(charge("CC-POSTED-1", "2026-12-01", "SQ *BLUEWAVE", -29.99))
        assertEquals(1, duplicates(file).size)
        val result = import(file, skip = emptySet())
        assertEquals(1, result.transactions)
        assertEquals(0, result.skippedAsDuplicates)
    }

    @Test fun payees_match_on_a_shared_word_or_the_same_start() {
        assertTrue(DuplicateMatcher.similarPayee("NETFLIX.COM", "NETFLIX.COM", null, "Netflix.com 866-579-7172 CA"))
        assertTrue(DuplicateMatcher.similarPayee("GREENBASKET", "GREENBASKET", "GREEN BASKET MARKT", "GREEN BASKET MARKT"))
        assertTrue("No usable name: amount and date decide", DuplicateMatcher.similarPayee(null, "POS DEBIT", null, "Coffee"))
        assertFalse("Bank boilerplate words don't count", DuplicateMatcher.similarPayee(null, "POS DEBIT SHELL", null, "POS DEBIT EXXON"))
    }

    // ---- CSV files (no account number: the user picks the account) ----

    private fun csv(name: String) = CsvBankFileReader().open(javaClass.getResource("/csv/$name")!!.readBytes(), name)

    /** demo-checking.csv into the account picked on the Columns step, as the view model does. */
    private suspend fun checkingCsvInto(target: ImportTargetRow): BankImportDraft {
        val f = csv("demo-checking.csv")
        return f.toDraft(f.guess, CsvAccount(target.account_type, target.masked_account_number.takeLast(4), target.currency_code))
    }

    @Test fun the_accounts_a_csv_can_go_into_show_the_last_4_and_leave_out_samples_and_closed_ones() = runTest {
        import(bank)
        val targets = BankFileImporter(db).importTargets(userId)
        assertEquals(listOf("****6789", "****4321"), targets.map { it.masked_account_number })
        assertTrue(targets.all { it.institution == "Harbor Community Bank" })
        db.openHelper.writableDatabase.execSQL("UPDATE bank_account SET closed_date = '2026-11-30' WHERE masked_account_number = '****4321'")
        assertEquals(listOf("****6789"), BankFileImporter(db).importTargets(userId).map { it.masked_account_number })
    }

    @Test fun a_csv_added_to_an_ofx_account_flags_the_overlap_and_keeps_the_banks_balance() = runTest {
        import(bank)
        val target = BankFileImporter(db).importTargets(userId).single { it.account_type == BankAccountType.CHECKING }
        val draft = checkingCsvInto(target)

        // MONTHLY SERVICE FEE 11/28 is in the vault from the QFX (with the bank's ID); the CSV has none of its own.
        val flagged = duplicates(draft)
        assertEquals(listOf("MONTHLY SERVICE FEE"), flagged.map { it.incoming.description })

        val result = import(draft, bankName = target.institution, skip = flagged.mapTo(HashSet()) { it.key })
        assertEquals(3, result.transactions)
        assertEquals(1, result.skippedAsDuplicates)
        assertEquals(1, result.accountsUpdated)
        val checking = db.commerceDao().bankAccounts(userId).single { it.account_type == BankAccountType.CHECKING }
        assertEquals(7381.11, checking.balance, 0.001)

        // The same CSV again adds nothing: its made-up IDs come out the same.
        val again = import(checkingCsvInto(target), bankName = target.institution, skip = duplicates(checkingCsvInto(target)).mapTo(HashSet()) { it.key })
        assertEquals(0, again.transactions)
        assertEquals(7381.11, db.commerceDao().bankAccounts(userId).single { it.account_type == BankAccountType.CHECKING }.balance, 0.001)
    }

    @Test fun a_card_csv_as_a_new_account_is_saved_with_the_amount_owed_typed_by_the_user() = runTest {
        val f = csv("demo-card.csv")
        val draft = f.toDraft(f.guess, CsvAccount(BankAccountType.CREDIT_CARD, "4321", balance = -194.04))
        val result = import(draft, bankName = "Harbor Community Bank")
        assertEquals(4, result.transactions)
        assertEquals(1, result.balancesMatched)
        val account = db.commerceDao().bankAccounts(userId).single()
        assertEquals("Credit card ****4321" to -194.04, account.account_name to Math.round(account.balance * 100) / 100.0)
    }

    @Test fun importing_again_fills_in_the_posted_date_category_and_type_of_transactions_already_saved() = runTest {
        val f = CsvBankFileReader().open(
            """
            Transaction Date,Post Date,Description,Category,Type,Amount,Memo
            11/28/2026,11/29/2026,CORNER COFFEE,Food & Drink,Sale,-4.50,
            11/25/2026,11/26/2026,HARDWARE BARN,Home,Sale,-38.17,
            """.trimIndent().toByteArray(),
            "Harbor1214_Activity_20261204.csv",
        )
        val account = CsvAccount(BankAccountType.CREDIT_CARD, "1214")
        // The first 2.1b build: post date as the date, no category or type kept.
        val old = f.toDraft(f.guess.copy(date = 1, postDate = null, category = null, type = null), account)
        import(old, bankName = "Chase")

        val result = import(f.toDraft(f.guess, account), bankName = "Chase")
        assertEquals(0, result.transactions)
        assertEquals(2, result.alreadyInVault)
        assertEquals(2, result.detailsAdded)
        val card = db.commerceDao().bankAccounts(userId).single()
        val rows = db.commerceDao().accountTransactions(userId, card.bank_account_id, 10)
        val coffee = rows.single { it.description == "CORNER COFFEE" }
        assertEquals(listOf("2026-11-28", "2026-11-29", "Food & Drink", "Sale"), listOf(coffee.transaction_date, coffee.posted_date, coffee.bank_category, coffee.bank_type))

        // A third time there is nothing left to add.
        assertEquals(0, import(f.toDraft(f.guess, account), bankName = "Chase").detailsAdded)
    }

    @Test fun possible_duplicates_left_unticked_give_the_vault_copy_their_details_and_id() = runTest {
        val f = CsvBankFileReader().open(
            """
            Transaction Date,Post Date,Description,Category,Type,Amount,Memo
            11/28/2026,11/29/2026,CORNER COFFEE,Food & Drink,Sale,-4.50,
            11/25/2026,11/26/2026,HARDWARE BARN,Home,Sale,-38.17,
            """.trimIndent().toByteArray(),
            "Harbor1214_Activity_20261204.csv",
        )
        val account = CsvAccount(BankAccountType.CREDIT_CARD, "1214")
        // A first import made with the purchase date as the only date: its made-up IDs differ from today's.
        import(f.toDraft(f.guess.copy(postDate = null, category = null, type = null), account), bankName = "Chase")

        val draft = f.toDraft(f.guess, account)
        val flagged = duplicates(draft)
        assertEquals(2, flagged.size)
        val result = import(draft, bankName = "Chase", skip = flagged.mapTo(HashSet()) { it.key }, sameAs = flagged.associate { it.key to it.existingId })
        assertEquals(0, result.transactions)
        assertEquals(2, result.detailsAdded)
        val card = db.commerceDao().bankAccounts(userId).single()
        val rows = db.commerceDao().accountTransactions(userId, card.bank_account_id, 10)
        assertEquals(2, rows.size)
        val coffee = rows.single { it.description == "CORNER COFFEE" }
        assertEquals(listOf("2026-11-28", "2026-11-29", "Food & Drink", "Sale"), listOf(coffee.transaction_date, coffee.posted_date, coffee.bank_category, coffee.bank_type))

        // The vault copies took the file's IDs: the same file now matches outright, nothing is flagged.
        assertEquals(emptyList<PossibleDuplicate>(), duplicates(f.toDraft(f.guess, account)))
        assertEquals(2, import(f.toDraft(f.guess, account), bankName = "Chase").alreadyInVault)
    }

    @Test fun rows_saved_with_the_amount_as_their_description_are_repaired_by_importing_the_file_again() = runTest {
        val f = CsvBankFileReader().open(
            """
            Transaction Date,Post Date,Description,Category,Type,Amount,Memo
            11/22/2026,11/23/2026,SP JOOLA.COM,Shopping,Sale,-118.76,
            11/21/2026,11/22/2026,HLU*HULUPLUS,Bills & Utilities,Sale,-13.49,
            """.trimIndent().toByteArray(),
            "Harbor1214_Activity_20261204.csv",
        )
        val account = CsvAccount(BankAccountType.CREDIT_CARD, "1214")
        fun descriptions() = db.commerceDao().let { dao ->
            kotlinx.coroutines.runBlocking {
                val card = dao.bankAccounts(userId).single()
                dao.accountTransactions(userId, card.bank_account_id, 10).map { it.description }.toSet()
            }
        }

        // First import with Description set to the Amount column, by mistake.
        import(f.toDraft(f.guess.copy(description = 5, postDate = null, category = null, type = null, date = 1), account), bankName = "Chase")
        assertEquals(setOf("-118.76", "-13.49"), descriptions())

        // Importing the file again: flagged (no payee words to compare), left unticked, merged and repaired.
        val draft = f.toDraft(f.guess, account)
        val flagged = duplicates(draft)
        assertEquals(2, flagged.size)
        val merged = import(draft, bankName = "Chase", skip = flagged.mapTo(HashSet()) { it.key }, sameAs = flagged.associate { it.key to it.existingId })
        assertEquals(0, merged.transactions)
        assertEquals(setOf("SP JOOLA.COM", "HLU*HULUPLUS"), descriptions())
    }

    @Test fun a_row_carrying_the_files_id_but_a_wrong_description_takes_the_files_description() = runTest {
        // The vault after the first merge build: the file's IDs adopted, the descriptions still the amounts.
        val f = csv("demo-card.csv")
        val right = f.toDraft(f.guess, CsvAccount(BankAccountType.CREDIT_CARD, "4321"))
        val account = right.accounts.single()
        val wrong = right.copy(accounts = listOf(account.copy(transactions = account.transactions.map { it.copy(description = "%.2f".format(it.amount), merchant = "%.2f".format(it.amount)) })))
        import(wrong, bankName = "Harbor Community Bank")

        val result = import(right, bankName = "Harbor Community Bank")
        assertEquals(0, result.transactions)
        assertEquals(4, result.detailsAdded)
        val card = db.commerceDao().bankAccounts(userId).single()
        val rows = db.commerceDao().accountTransactions(userId, card.bank_account_id, 10)
        assertEquals(account.transactions.map { it.description }.toSet(), rows.filter { it.description != BankFileImporter.ADJUSTMENT_DESCRIPTION }.map { it.description }.toSet())
        assertTrue(rows.filter { it.description != BankFileImporter.ADJUSTMENT_DESCRIPTION }.all { it.merchant_name == it.description })
    }

    @Test fun a_banks_own_id_is_never_replaced_by_a_made_up_one() = runTest {
        import(bank) // SQ *BLUEWAVE -29.99 on 2026-11-30 with FITID CC-2004
        val f = csv("demo-card.csv")
        val draft = f.toDraft(f.guess, CsvAccount(BankAccountType.CREDIT_CARD, "4321"))
        val flagged = duplicates(draft)
        assertEquals(1, flagged.size)
        import(draft, bankName = "Harbor Community Bank", skip = flagged.mapTo(HashSet()) { it.key }, sameAs = flagged.associate { it.key to it.existingId })
        val ids = mutableListOf<String>()
        db.openHelper.readableDatabase.query("SELECT external_transaction_id FROM banking_transaction WHERE description = 'SQ *BLUEWAVE' AND amount = -29.99").use { c -> while (c.moveToNext()) ids += c.getString(0) }
        assertEquals(listOf("CC-2004"), ids)
    }

    // ---- QuickBooks Online's bank export, and business accounts ----

    @Test fun a_quickbooks_bank_export_keeps_each_purpose_and_a_ticked_account_becomes_business() = runTest {
        val f = csv("demo-quickbooks-bank.csv")
        val draft = f.toDraft(f.guess, CsvAccount(BankAccountType.CREDIT_CARD, "1234"))
        import(draft, bankName = "Demo Bank", business = mapOf(draft.accounts[0].key to " Tran Consulting LLC "))

        val account = db.commerceDao().bankAccounts(userId).single()
        assertEquals(BankAccountUse.BUSINESS to "Tran Consulting LLC", account.account_use to account.business_name)
        val rows = db.commerceDao().accountTransactions(userId, account.bank_account_id, limit = 50).associateBy { it.description }
        assertEquals("Its own purpose wins", BankAccountUse.PERSONAL, rows.getValue("Stream Plus").purpose)
        assertEquals("No purpose: the account's", BankAccountUse.BUSINESS, rows.getValue("Grocer Co #12").purpose)
        assertEquals("Grocer Co", rows.getValue("Grocer Co #12").merchant_name)
        assertEquals("Meals", rows.getValue("Corner Bistro").bank_category)
        assertEquals(BankTransactionType.TRANSFER, rows.getValue("Payment Thank You").transaction_type)

        // Unticked on a later import: the account stays as it is.
        import(draft, bankName = "Demo Bank")
        assertEquals(BankAccountUse.BUSINESS, db.commerceDao().bankAccounts(userId).single().account_use)
    }

    @Test fun importing_again_with_the_purpose_column_fills_it_in() = runTest {
        val f = csv("demo-quickbooks-bank.csv")
        val card = CsvAccount(BankAccountType.CREDIT_CARD, "1234")
        import(f.toDraft(f.guess.copy(purpose = null), card), bankName = "Demo Bank")
        val result = import(f.toDraft(f.guess, card), bankName = "Demo Bank")
        assertEquals(0, result.transactions)
        assertEquals("The 4 rows that say Business or Personal", 4, result.detailsAdded)
        val id = db.commerceDao().bankAccounts(userId).single().bank_account_id
        assertEquals(BankAccountUse.BUSINESS, rowsIn(id).single { it.description == "Corner Bistro" }.purpose)
    }

    @Test fun a_payee_the_user_marked_keeps_their_choice_in_later_imports() = runTest {
        val f = csv("demo-quickbooks-bank.csv")
        val draft = f.toDraft(f.guess, CsvAccount(BankAccountType.CREDIT_CARD, "1234"))
        import(draft, bankName = "Demo Bank")
        val importer = BankFileImporter(db)
        val firstId = db.commerceDao().bankAccounts(userId).single().bank_account_id
        val bistro = rowsIn(firstId).single { it.description == "Corner Bistro" }
        assertEquals("The file says Business", BankAccountUse.BUSINESS, bistro.purpose)

        // Only this one: nothing remembered.
        importer.classify(userId, bistro.banking_transaction_id, bistro.payee, samePayee = false, choice = SpendingChoice.PERSONAL)
        assertTrue(db.commerceDao().payeeRules(userId).isEmpty())
        // All from this payee: remembered, and a later import of the same rows follows it, not the file.
        assertEquals(1, importer.classify(userId, bistro.banking_transaction_id, bistro.payee, samePayee = true, choice = SpendingChoice.PERSONAL))
        importer.deleteAccount(userId, firstId)
        import(draft, bankName = "Demo Bank")
        val again = rowsIn(db.commerceDao().bankAccounts(userId).single().bank_account_id)
        assertEquals(BankAccountUse.PERSONAL, again.single { it.description == "Corner Bistro" }.purpose)
        assertEquals("Other payees still follow the file", BankAccountUse.PERSONAL, again.single { it.description == "Stream Plus" }.purpose)
    }

    @Test fun a_payee_marked_not_spending_is_left_out_now_and_after_import_and_can_be_put_back() = runTest {
        val f = csv("demo-quickbooks-bank.csv")
        val draft = f.toDraft(f.guess, CsvAccount(BankAccountType.CREDIT_CARD, "1234"))
        import(draft, bankName = "Demo Bank")
        val importer = BankFileImporter(db)
        val accountId = db.commerceDao().bankAccounts(userId).single().bank_account_id
        val bistro = rowsIn(accountId).single { it.description == "Corner Bistro" }
        assertTrue(BankTransactionRules.isSpending(bistro))

        importer.classify(userId, bistro.banking_transaction_id, bistro.payee, samePayee = true, choice = SpendingChoice.NOT_SPENDING)
        assertFalse(BankTransactionRules.isSpending(rowsIn(accountId).single { it.description == "Corner Bistro" }))
        val rule = db.commerceDao().payeeRules(userId).single()
        assertEquals("Not spending: no purpose to remember", false to null, rule.counts_as_spending to rule.purpose)

        importer.deleteAccount(userId, accountId)
        import(draft, bankName = "Demo Bank")
        val newId = db.commerceDao().bankAccounts(userId).single().bank_account_id
        val again = rowsIn(newId).single { it.description == "Corner Bistro" }
        assertFalse("The rule follows it into a new import", BankTransactionRules.isSpending(again))

        // The user's say also overrides the vault's own rules the other way.
        importer.classify(userId, again.banking_transaction_id, again.payee, samePayee = true, choice = SpendingChoice.BUSINESS)
        val back = rowsIn(newId).single { it.description == "Corner Bistro" }
        assertTrue(BankTransactionRules.isSpending(back))
        assertEquals(BankAccountUse.BUSINESS, back.purpose)
        assertEquals(true, db.commerceDao().payeeRules(userId).single().counts_as_spending)
    }

    @Test fun a_payee_is_the_same_without_the_reference_number_each_payment_carries() {
        val p = BankTransactionRules::payeeOf
        assertEquals("Online Payment To HL", p(null, "Online Payment 31579910608 To HL"))
        assertEquals(p(null, "Online Payment 31579910608 To HL"), p(null, "Online Payment 32011458822 To HL"))
        assertEquals("Spaces collapse", "JPMORGAN CHASE CHASE ACH", p(null, "JPMORGAN CHASE   CHASE ACH"))
        assertEquals("Short numbers are part of a name", "7-ELEVEN 3921", p(null, "7-ELEVEN 3921"))
        assertEquals("Account endings stay", "Online Transfer from CHK ...5170", p(null, "Online Transfer from CHK ...5170"))
        assertEquals("The merchant name wins", "Green Basket", p("Green Basket", "POS 123456789 GREEN BASKET #12"))
        assertEquals("Nothing but a number: kept", "12345678", p(null, "12345678"))
    }

    @Test fun marking_one_online_payment_marks_the_next_months_too() = runTest {
        val f = csv("demo-quickbooks-bank.csv")
        import(f.toDraft(f.guess, CsvAccount(BankAccountType.CHECKING, "8888")), bankName = "Demo Bank")
        val accountId = db.commerceDao().bankAccounts(userId).single().bank_account_id
        val dao = db.commerceDao()
        listOf("2026-10-12" to "Online Payment 31579910608 To HL", "2026-11-12" to "Online Payment 32011458822 To HL").forEach { (date, text) ->
            dao.insertBankTransaction(
                com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankingTransactionEntity(
                    bank_account_id = accountId, transaction_date = date, transaction_type = BankTransactionType.DEBIT,
                    description = text, amount = -4000.0, currency_code = "USD",
                ),
            )
        }
        val importer = BankFileImporter(db)
        val first = rowsIn(accountId).first { it.description.startsWith("Online Payment") }
        assertEquals("Online Payment To HL", first.payee)
        assertEquals(2, importer.payeeCount(userId, first.payee))
        assertEquals(2, importer.classify(userId, first.banking_transaction_id, first.payee, samePayee = true, choice = SpendingChoice.NOT_SPENDING))
        assertTrue(rowsIn(accountId).filter { it.description.startsWith("Online Payment") }.none { BankTransactionRules.isSpending(it) })
        assertEquals("Online Payment To HL", dao.payeeRules(userId).single().payee)
    }

    @Test fun spending_the_user_confirmed_counts_even_when_the_wording_looks_like_a_card_payment() {
        val row = BankTransactionRow(
            banking_transaction_id = 1, bank_account_id = 1, account_name = null, account_type = BankAccountType.CHECKING,
            transaction_date = "2026-11-02", transaction_type = BankTransactionType.DEBIT,
            description = "CHASE CREDIT CRD AUTOPAY", amount = -100.0, merchant_name = null,
        )
        assertFalse(BankTransactionRules.isSpending(row))
        assertTrue(BankTransactionRules.isSpending(row.copy(counts_as_spending = true)))
        assertFalse(BankTransactionRules.isSpending(row.copy(description = "Grocer", counts_as_spending = false)))
    }

    // ---- Undoing a file imported into the wrong account ----

    private suspend fun account(type: BankAccountType) = db.commerceDao().bankAccounts(userId).single { it.account_type == type }
    private suspend fun rowsIn(accountId: Long) = db.commerceDao().accountTransactions(userId, accountId, limit = 500)
    private fun cardCsvIds() = csv("demo-card.csv").let { f -> f.read(f.guess).transactions.map { it.externalId } }

    // Two downloads of one card in two layouts that overlap on one purchase (Corner Cafe), as a bank's
    // activity export and an accounting export of the same card. Made-up rows.
    private val cardActivity = """
        Transaction Date,Post Date,Description,Category,Type,Amount,Memo
        11/10/2026,11/11/2026,CORNER CAFE,Food & Drink,Sale,-12.50,
        11/05/2026,11/06/2026,BOOK NOOK,Shopping,Sale,-30.00,
    """.trimIndent()
    private val cardLedger = """
        Date,Bank description,Spent,Received,From/To,Purpose,Match/Categorize
        11/10/2026,CORNER CAFE,12.50,,CORNER CAFE,Personal,
        11/20/2026,GAS STOP,40.00,,GAS STOP,Personal,
    """.trimIndent()

    private fun cardDraft(text: String, name: String) =
        CsvBankFileReader().open(text.toByteArray(), name).let { it.toDraft(it.guess, CsvAccount(BankAccountType.CREDIT_CARD, "4242")) }

    /** Imports [first] then [second], leaving the overlap unticked as the review screen does. */
    private suspend fun bothCardFiles(first: BankImportDraft, second: BankImportDraft): Long {
        import(first, bankName = "Demo Bank")
        val dups = BankFileImporter(db).possibleDuplicates(userId, second)
        assertEquals(1, dups.size)
        import(second, bankName = "Demo Bank", skip = dups.mapTo(HashSet()) { it.key }, sameAs = dups.associate { it.key to it.existingId })
        return db.commerceDao().bankAccounts(userId).single().bank_account_id
    }

    private fun idsOf(draft: BankImportDraft) = draft.accounts.single().transactions.map { it.externalId }

    @Test fun undoing_one_of_two_overlapping_files_keeps_what_the_other_also_has() = runTest {
        val ledger = cardDraft(cardLedger, "ledger.csv")
        val activity = cardDraft(cardActivity, "activity.csv")
        val accountId = bothCardFiles(ledger, activity)
        assertEquals(setOf("CORNER CAFE", "BOOK NOOK", "GAS STOP"), rowsIn(accountId).map { it.description }.toSet())

        val importer = BankFileImporter(db)
        val preview = importer.removalPreview(userId, accountId, idsOf(activity))
        assertEquals("Book Nook only", 1 to 1, preview.found to preview.shared)
        importer.removeFileTransactions(userId, accountId, idsOf(activity))
        assertEquals("The shared purchase stays", setOf("CORNER CAFE", "GAS STOP"), rowsIn(accountId).map { it.description }.toSet())

        // It is the ledger file's again: undoing that one now takes it, and importing the activity file again brings Book Nook back only.
        importer.removeFileTransactions(userId, accountId, idsOf(ledger))
        assertTrue(rowsIn(accountId).isEmpty())
    }

    @Test fun undoing_the_first_file_keeps_what_the_second_also_had_and_neither_file_doubles_it() = runTest {
        val ledger = cardDraft(cardLedger, "ledger.csv")
        val activity = cardDraft(cardActivity, "activity.csv")
        val accountId = bothCardFiles(ledger, activity)
        val importer = BankFileImporter(db)

        importer.removeFileTransactions(userId, accountId, idsOf(ledger))
        assertEquals("Gas Stop goes; Corner Cafe stays for the activity file", setOf("CORNER CAFE", "BOOK NOOK"), rowsIn(accountId).map { it.description }.toSet())

        // Either file again adds nothing twice.
        import(activity, bankName = "Demo Bank")
        assertEquals(2, rowsIn(accountId).size)
        assertTrue("The shared row is known by both IDs, so no duplicate question", importer.possibleDuplicates(userId, activity).isEmpty())
        val dups = importer.possibleDuplicates(userId, ledger)
        import(ledger, bankName = "Demo Bank", skip = dups.mapTo(HashSet()) { it.key }, sameAs = dups.associate { it.key to it.existingId })
        assertEquals(3, rowsIn(accountId).size)
    }

    @Test fun a_card_csv_imported_into_checking_by_mistake_is_taken_out_and_the_balance_kept() = runTest {
        import(bank)
        val checking = BankFileImporter(db).importTargets(userId).single { it.account_type == BankAccountType.CHECKING }
        val f = csv("demo-card.csv")
        import(f.toDraft(f.guess, CsvAccount(checking.account_type, "6789", checking.currency_code)), bankName = checking.institution)
        val id = checking.bank_account_id
        assertEquals(11, rowsIn(id).size) // 6 + adjustment + the card's 4
        val cardBefore = rowsIn(account(BankAccountType.CREDIT_CARD).bank_account_id)

        val importer = BankFileImporter(db)
        val fileIds = cardCsvIds() + BankFileImporter.BALANCE_ADJUSTMENT // never removed, even if asked
        val preview = importer.removalPreview(userId, id, fileIds)
        assertEquals(Triple(4, 4, true), Triple(preview.inFile, preview.found, preview.balanceKept))
        assertEquals("The preview changes nothing", 11, rowsIn(id).size)

        assertEquals(preview, importer.removeFileTransactions(userId, id, fileIds))
        val left = rowsIn(id)
        assertEquals(7, left.size)
        assertTrue(left.any { it.description == BankFileImporter.ADJUSTMENT_DESCRIPTION })
        assertEquals(5081.21, account(BankAccountType.CHECKING).balance, 0.001)
        assertEquals("The card account isn't touched", cardBefore, rowsIn(account(BankAccountType.CREDIT_CARD).bank_account_id))

        assertEquals("Removing again finds nothing", 0, importer.removeFileTransactions(userId, id, fileIds).found)
    }

    @Test fun without_an_adjustment_row_the_balance_drops_by_what_is_removed() = runTest {
        val f = csv("demo-card.csv")
        import(f.toDraft(f.guess, CsvAccount(BankAccountType.CREDIT_CARD, "4321")), bankName = "Harbor Community Bank")
        val card = account(BankAccountType.CREDIT_CARD)
        val done = BankFileImporter(db).removeFileTransactions(userId, card.bank_account_id, cardCsvIds())
        assertEquals(4, done.found)
        assertFalse(done.balanceKept)
        assertEquals(Math.round(card.balance * 100) / 100.0, done.amount, 0.001)
        assertEquals(0.0, account(BankAccountType.CREDIT_CARD).balance, 0.001)
    }

    @Test fun only_the_named_account_of_its_owner_is_touched() = runTest {
        import(bank)
        val checkingIds = bank.accounts[0].transactions.map { it.externalId }
        val importer = BankFileImporter(db)
        assertEquals(0, importer.removeFileTransactions(userId, account(BankAccountType.CREDIT_CARD).bank_account_id, checkingIds).found)
        assertEquals(-97.40, account(BankAccountType.CREDIT_CARD).balance, 0.001)

        val stranger = db.coreDao().insertUser(IndividualUserEntity(first_name = "Eve", last_name = "Other"))
        try {
            importer.removeFileTransactions(stranger, account(BankAccountType.CHECKING).bank_account_id, checkingIds)
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        assertEquals(7, rowsIn(account(BankAccountType.CHECKING).bank_account_id).size)
    }

    @Test fun deleting_an_account_removes_it_with_its_transactions_and_nothing_else() = runTest {
        import(bank)
        val card = account(BankAccountType.CREDIT_CARD)
        val checkingRows = rowsIn(account(BankAccountType.CHECKING).bank_account_id)
        val stranger = db.coreDao().insertUser(IndividualUserEntity(first_name = "Eve", last_name = "Other"))
        val importer = BankFileImporter(db)

        assertNull("Not the stranger's account: nothing changes", importer.deleteAccount(stranger, card.bank_account_id))
        assertEquals(2, db.commerceDao().bankAccounts(userId).size)

        assertEquals("4 card transactions + its adjustment row", 5, importer.deleteAccount(userId, card.bank_account_id))
        assertEquals(listOf(BankAccountType.CHECKING), db.commerceDao().bankAccounts(userId).map { it.account_type })
        assertEquals(0, db.commerceDao().transactionCount(card.bank_account_id))
        assertEquals(checkingRows, rowsIn(account(BankAccountType.CHECKING).bank_account_id))

        // Importing the file again brings it back.
        import(bank)
        assertEquals(2, db.commerceDao().bankAccounts(userId).size)
    }

    @Test fun picking_the_same_file_again_gives_the_ids_the_import_gave() = runTest {
        val app = RuntimeEnvironment.getApplication()
        val ids = BankFileIds(app, CsvLayoutStore(app))
        assertEquals(card.transactions.map { it.externalId }, ids.idsIn("demo-bank.qfx", file("demo-bank.qfx"), "****4321"))
        assertEquals(cardCsvIds(), ids.idsIn("demo-card.csv", javaClass.getResource("/csv/demo-card.csv")!!.readBytes(), "****6789"))
        try {
            ids.idsIn("demo-bank.qfx", file("demo-bank.qfx"), "****0000")
            fail("Expected BankFileException")
        } catch (e: BankFileException) {
            assertTrue(e.message!!, e.message!!.contains("none is ****0000"))
        }
    }

    // ---- The Banking agent answers from the import ----

    private val agent by lazy { GenericAgent(RealSeed.catalog, RealSeed.catalog.agent("BANKING")!!, BankingTools.all(RoomBankingVault(db.commerceDao()), clock)) }

    private suspend fun ask(intent: IntentKey, slots: Map<String, String> = emptyMap()): String {
        val route = Route(intent.industry, intent.name, slots, confidence = 1f)
        val consent = PolicyDecision(AiDecision.APPROVE, "test", agent.needs(route).categories, emptySet())
        return (agent.start(TaskScope("t1", userId, route, TaskContext(), consent)) as StepResult.Answer).text
    }

    @Test fun the_banking_agent_answers_from_an_imported_file() = runTest {
        import(bank)
        val balances = ask(Banking.ACCOUNT_BALANCE)
        assertTrue(balances, balances.contains("• Checking ****6789 (checking, Harbor Community Bank): \$5,081.21"))
        assertTrue(balances, balances.contains("you owe \$97.40"))

        // Last month's spending leaves out the card payment, the transfer, pay and the balance row.
        assertEquals(
            "You spent \$1,655.59 last month across 6 charges. Top 5:\n" +
                "• MAPLE COURT APTS: \$1,500.00\n" +
                "• GREEN BASKET MARKT & DELI: \$86.12\n" +
                "• SQ *BLUEWAVE: \$29.99\n" +
                "• NETFLIX.COM: \$15.49\n" +
                "• MONTHLY SERVICE FEE: \$12.00",
            ask(Banking.SPENDING_SUMMARY, mapOf("time_range" to "last_month")),
        )
        // "how much do i spent on november 30": one day, not the last 30 days.
        val nov30 = ask(Banking.SPENDING_SUMMARY, mapOf("time_range" to "date:11-30"))
        assertTrue(nov30, nov30.startsWith("You spent \$29.99 on Nov 30 across 1 charge."))
        assertEquals("I found no spending on Dec 1 in your vault.", ask(Banking.SPENDING_SUMMARY, mapOf("time_range" to "date:12-01")))
    }
}
