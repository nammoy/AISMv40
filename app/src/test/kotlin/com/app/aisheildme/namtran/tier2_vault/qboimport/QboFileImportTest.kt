package com.app.aisheildme.namtran.tier2_vault.qboimport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFileReader
import com.app.aisheildme.namtran.tier4_vendor.qbo.QboDemoFiles
import com.app.aisheildme.namtran.tier4_vendor.qbo.QboDemoFiles.CHECKING
import com.app.aisheildme.namtran.tier4_vendor.qbo.QboReportReader
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** QuickBooks Online exports saved into a real (in-memory) vault's qbo_* tables. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QboFileImportTest {

    private lateinit var db: AppDatabase
    private var userId = 0L
    private val importer get() = QboFileImporter(db)
    private val finance get() = db.financeDao()

    private fun xlsx(rows: List<List<Any?>>) = QboReportReader().read(CsvBankFileReader().rows(QboDemoFiles.xlsx(rows), "r.xlsx"))
    private val detail get() = xlsx(QboDemoFiles.detailByAccount)
    private val list get() = QboReportReader().read(CsvBankFileReader().rows(QboDemoFiles.listByDateCsv.toByteArray()))

    @Before fun setUp() = runTest {
        db = newVaultDb()
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "Lovelace"))
    }

    @After fun tearDown() = db.close()

    private suspend fun company() = finance.qboCompanies(userId).single()

    @Test fun transactions_with_their_lines_accounts_and_vendors() = runTest {
        val preview = importer.preview(userId, QboDemoFiles.COMPANY, detail)
        assertFalse(preview.companyKnown)
        assertEquals(7, preview.newTransactions)
        assertEquals(7, preview.newAccounts)

        val r = importer.import(userId, detail, QboDemoFiles.COMPANY)
        assertTrue(r.companyAdded)
        assertEquals(7, r.transactions)
        assertEquals(7, r.accountsAdded)
        assertEquals(3, r.vendorsAdded) // Adobe, City Water Utility, Print Pros
        assertEquals(1, r.customersAdded) // Bayview Dental

        val c = company()
        assertEquals(QboDemoFiles.COMPANY, c.company_name)
        val txns = finance.qboTransactions(c.qbo_company_id)
        assertEquals(7, txns.size)
        val vendors = finance.qboVendors(c.qbo_company_id).associateBy { it.qbo_vendor_id }
        val adobe = txns.single { vendors[it.qbo_vendor_id]?.display_name == "Adobe" }
        assertEquals(54.99, adobe.total_amount, 0.0)
        val accounts = finance.qboAccounts(c.qbo_company_id)
        assertTrue(accounts.all { it.account_type == QboFileImporter.UNKNOWN_TYPE })

        // Kept apart from bank transactions, so Banking answers never count these.
        assertEquals(0, count("banking_transaction"))
        assertEquals(14, count("qbo_transaction_line"))
    }

    @Test fun the_same_export_again_or_the_list_by_date_adds_nothing() = runTest {
        importer.import(userId, detail, QboDemoFiles.COMPANY)
        val again = importer.import(userId, detail, QboDemoFiles.COMPANY)
        assertEquals(0, again.transactions)
        assertEquals(7, again.alreadyInVault)
        assertFalse(again.companyAdded)

        val other = importer.preview(userId, QboDemoFiles.COMPANY, list)
        assertTrue(other.companyKnown)
        assertEquals(0, other.newTransactions)
        assertEquals(0, importer.import(userId, list, QboDemoFiles.COMPANY).transactions)
        assertEquals(14, count("qbo_transaction_line"))
    }

    @Test fun the_account_list_fills_in_types_and_the_vendor_list_contacts() = runTest {
        importer.import(userId, detail, QboDemoFiles.COMPANY)
        val r = importer.import(userId, xlsx(QboDemoFiles.accountList), QboDemoFiles.COMPANY.uppercase()) // same company, any case
        assertEquals(0, r.accountsAdded)
        assertEquals(7, r.accountsUpdated)
        val checking = finance.qboAccounts(company().qbo_company_id).single { it.account_name == CHECKING }
        assertEquals("Bank", checking.account_type)
        assertEquals("Checking", checking.account_subtype)

        importer.import(userId, xlsx(QboDemoFiles.vendorList), QboDemoFiles.COMPANY)
        val pp = finance.qboVendors(company().qbo_company_id).single { it.display_name == "Print Pros" }
        assertEquals("orders@printpros.example", pp.email)
        assertEquals(3, finance.qboVendors(company().qbo_company_id).size)
    }

    @Test fun the_account_list_first_then_transactions() = runTest {
        val r1 = importer.import(userId, xlsx(QboDemoFiles.accountList), QboDemoFiles.COMPANY)
        assertEquals(7, r1.accountsAdded)
        val r2 = importer.import(userId, detail, QboDemoFiles.COMPANY)
        assertEquals(0, r2.accountsAdded)
        val lines = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM qbo_transaction_line WHERE qbo_account_id IS NULL")
            .use { it.moveToFirst(); it.getInt(0) }
        assertEquals(0, lines)
    }

    private fun count(table: String): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getInt(0) }
}
