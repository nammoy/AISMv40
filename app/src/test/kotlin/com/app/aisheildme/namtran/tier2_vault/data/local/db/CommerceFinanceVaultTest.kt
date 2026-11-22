package com.app.aisheildme.namtran.tier2_vault.data.local.db

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankingTransactionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditBureauName
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditKarmaProfileEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditScoreHistoryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.PurchaseLineItemEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.PurchaseOrderEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboCompanyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboTransactionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboTransactionLineEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboTransactionType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RetailReturnEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultSchemaExtras
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Purchase / Retail / Banking / QBO / Credit Karma: integrity, seeds and queries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommerceFinanceVaultTest {

    private lateinit var db: AppDatabase
    private val commerce get() = db.commerceDao()
    private val finance get() = db.financeDao()
    private var userId = 0L

    @Before fun setUp() = runTest {
        db = newVaultDb()
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "L"))
    }

    @After fun tearDown() = db.close()

    @Test
    fun creditReferenceDataIsSeededExactlyOnce() = runTest {
        assertEquals(4L, db.sql.scalar("SELECT COUNT(*) FROM credit_bureau"))
        assertEquals(7L, db.sql.scalar("SELECT COUNT(*) FROM credit_account_type"))
        assertEquals(6L, db.sql.scalar("SELECT COUNT(*) FROM credit_factor"))
        assertEquals(2L, db.sql.scalar("SELECT COUNT(*) FROM credit_score_model"))

        // Re-running the extras (as every later migration does) must not duplicate the FICO row,
        // whose NULL model_version escapes UNIQUE(model_name, model_version).
        VaultSchemaExtras.apply(db.sql)
        VaultSchemaExtras.apply(db.sql)
        assertEquals(2L, db.sql.scalar("SELECT COUNT(*) FROM credit_score_model"))
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM credit_score_model WHERE model_name = 'FICO'"))
        assertEquals(4L, db.sql.scalar("SELECT COUNT(*) FROM credit_bureau"))
    }

    @Test
    fun purchaseLinesCascadeButReturnedLinesBlockDeletion() = runTest {
        val orgId = db.coreDao().organizationId("Target", OrganizationType.RETAILER)
        val purchaseId = commerce.insertPurchase(PurchaseOrderEntity(user_id = userId, organization_id = orgId, purchase_date = "2026-01-02", order_number = "A1"))
        val lineId = commerce.insertLine(PurchaseLineItemEntity(purchase_id = purchaseId, item_description = "Lamp", quantity = 2.0, unit_price = 10.0, line_total = 20.0))
        commerce.insertLine(PurchaseLineItemEntity(purchase_id = purchaseId, item_description = "Bulb", quantity = 4.0, unit_price = 1.0, line_total = 4.0))
        commerce.insertReturn(RetailReturnEntity(purchase_line_id = lineId, return_date = "2026-01-05", quantity_returned = 1.0, refund_amount = 10.0))

        val lines = commerce.linesWithReturns(purchaseId)
        assertEquals(listOf(1.0, 0.0), lines.map { it.quantity_returned })

        // retail_return -> purchase_line_item is NO ACTION, so the cascade from purchase_order is blocked.
        assertConstraintFails("FOREIGN KEY") { db.sql.execSQL("DELETE FROM purchase_order WHERE purchase_id = $purchaseId") }

        db.sql.execSQL("DELETE FROM retail_return")
        db.sql.execSQL("DELETE FROM purchase_order WHERE purchase_id = $purchaseId")
        assertEquals(0L, db.sql.scalar("SELECT COUNT(*) FROM purchase_line_item"))
    }

    @Test
    fun orderNumberUniquePerOrganization() = runTest {
        val orgId = db.coreDao().organizationId("Target", OrganizationType.RETAILER)
        commerce.insertPurchase(PurchaseOrderEntity(user_id = userId, organization_id = orgId, purchase_date = "2026-01-02", order_number = "A1"))
        assertConstraintFails("UNIQUE") {
            commerce.insertPurchase(PurchaseOrderEntity(user_id = userId, organization_id = orgId, purchase_date = "2026-01-03", order_number = "A1"))
        }
    }

    @Test
    fun bankingTransactionsQueryAndBalance() = runTest {
        val bankId = db.coreDao().organizationId("Chase", OrganizationType.BANK)
        val acct = commerce.insertBankAccount(BankAccountEntity(user_id = userId, organization_id = bankId, account_type = BankAccountType.CHECKING, masked_account_number = "****1234"))
        commerce.insertBankTransaction(BankingTransactionEntity(bank_account_id = acct, transaction_date = "2026-01-01", transaction_type = BankTransactionType.CREDIT, description = "Pay", amount = 1000.0, external_transaction_id = "t1"))
        commerce.insertBankTransaction(BankingTransactionEntity(bank_account_id = acct, transaction_date = "2026-01-15", transaction_type = BankTransactionType.DEBIT, description = "Rent", amount = -400.0, external_transaction_id = "t2"))
        commerce.insertBankTransaction(BankingTransactionEntity(bank_account_id = acct, transaction_date = "2026-02-01", transaction_type = BankTransactionType.FEE, description = "Fee", amount = -5.0, external_transaction_id = "t3"))

        assertEquals(595.0, commerce.balance(acct), 0.001)
        assertEquals(listOf("Rent", "Pay"), commerce.transactions(acct, "2026-01-01", "2026-01-31").map { it.description })
        // Same external id twice for one account is a duplicate import.
        assertConstraintFails("UNIQUE") {
            commerce.insertBankTransaction(BankingTransactionEntity(bank_account_id = acct, transaction_date = "2026-02-01", transaction_type = BankTransactionType.FEE, description = "Fee", amount = -5.0, external_transaction_id = "t3"))
        }
        assertConstraintFails("banking_transaction.transaction_type") {
            db.sql.execSQL("INSERT INTO banking_transaction(bank_account_id, transaction_date, transaction_type, description, amount) VALUES ($acct, 'd', 'GIFT', 'x', 1)")
        }
    }

    @Test
    fun qboLinesCascadeAndLineNumbersAreUnique() = runTest {
        val company = finance.insertQboCompany(QboCompanyEntity(user_id = userId, realm_id = "123", company_name = "Ada LLC"))
        val txn = finance.insertQboTransaction(QboTransactionEntity(qbo_company_id = company, qbo_external_id = "INV-1", transaction_type = QboTransactionType.INVOICE, transaction_date = "2026-01-01", total_amount = 50.0))
        finance.insertQboLine(QboTransactionLineEntity(qbo_transaction_id = txn, line_number = 1, amount = 50.0))
        assertConstraintFails("UNIQUE") { finance.insertQboLine(QboTransactionLineEntity(qbo_transaction_id = txn, line_number = 1, amount = 1.0)) }

        db.coreDao().deleteUser(userId) // user -> qbo_company -> qbo_transaction -> lines
        assertEquals(0L, db.sql.scalar("SELECT COUNT(*) FROM qbo_transaction_line"))
    }

    @Test
    fun creditScoreHistoryUsesSeededReferenceRows() = runTest {
        val profile = finance.insertCreditProfile(CreditKarmaProfileEntity(user_id = userId, external_member_id = "ck-1"))
        val bureau = finance.bureauId(CreditBureauName.TRANSUNION)!!
        val model = finance.scoreModels().first { it.model_name == "VANTAGESCORE" }.credit_score_model_id
        finance.insertScore(CreditScoreHistoryEntity(credit_karma_profile_id = profile, credit_bureau_id = bureau, credit_score_model_id = model, score_value = 700, score_date = "2026-01-01"))
        finance.insertScore(CreditScoreHistoryEntity(credit_karma_profile_id = profile, credit_bureau_id = bureau, credit_score_model_id = model, score_value = 720, score_date = "2026-02-01"))
        assertEquals(720L, finance.latestScore(profile)?.score_value)
        assertConstraintFails("FOREIGN KEY") {
            finance.insertScore(CreditScoreHistoryEntity(credit_karma_profile_id = profile, credit_bureau_id = 999, credit_score_model_id = model, score_value = 1, score_date = "2026-03-01"))
        }
        assertConstraintFails("credit_bureau.bureau_name") {
            db.sql.execSQL("INSERT INTO credit_bureau(bureau_name) VALUES ('ACME')")
        }
    }
}
