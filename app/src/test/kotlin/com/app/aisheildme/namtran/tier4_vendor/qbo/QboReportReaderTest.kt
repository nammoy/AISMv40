package com.app.aisheildme.namtran.tier4_vendor.qbo

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboTransactionType
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboPartyKind
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboReportKind
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFileReader
import com.app.aisheildme.namtran.tier4_vendor.qbo.QboDemoFiles.CHECKING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** QuickBooks Online report exports (made-up, laid out as QuickBooks exports them) read into drafts. */
class QboReportReaderTest {

    private val reader = QboReportReader()
    private fun rows(xlsx: List<List<Any?>>) = CsvBankFileReader().rows(QboDemoFiles.xlsx(xlsx), "report.xlsx")

    @Test fun each_report_is_recognised() {
        assertEquals(QboReportKind.TRANSACTIONS, reader.detect(rows(QboDemoFiles.detailByAccount)))
        assertEquals(QboReportKind.TRANSACTIONS, reader.detect(CsvBankFileReader().rows(QboDemoFiles.listByDateCsv.toByteArray())))
        assertEquals(QboReportKind.ACCOUNTS, reader.detect(rows(QboDemoFiles.accountList)))
        assertEquals(QboReportKind.VENDORS, reader.detect(rows(QboDemoFiles.vendorList)))
        // A bank's own download is not a QuickBooks report.
        val bank = CsvBankFileReader().rows(javaClass.getResource("/csv/demo-checking.csv")!!.readBytes())
        assertNull(reader.detect(bank))
    }

    @Test fun detail_by_account_gives_each_transaction_once_with_both_sides() {
        val d = reader.read(rows(QboDemoFiles.detailByAccount))
        assertEquals(QboDemoFiles.COMPANY, d.companyName)
        assertEquals("Transaction Detail by Account", d.reportTitle)
        assertEquals("November 1 - December 7, 2026", d.period)
        assertEquals(7, d.transactions.size)
        d.transactions.forEach { assertEquals(it.typeText, 2, it.lines.size) }
        assertEquals(mapOf("total rows" to 8), d.skipped)

        val adobe = d.transactions.single { it.name == "Adobe" }
        assertEquals("2026-12-01", adobe.date)
        assertEquals(QboTransactionType.EXPENSE, adobe.type)
        assertEquals(QboPartyKind.VENDOR, adobe.partyKind)
        assertEquals(54.99, adobe.total, 0.0)
        assertEquals(mapOf(CHECKING to -54.99, "Software & Subscriptions" to 54.99), adobe.lines.associate { it.account to it.amount })
        assertEquals("Creative Cloud", adobe.memo)

        val invoice = d.transactions.single { it.typeText == "Invoice" }
        assertEquals(QboTransactionType.INVOICE, invoice.type)
        assertEquals(QboPartyKind.CUSTOMER, invoice.partyKind)
        assertEquals("1001", invoice.number)
        assertEquals(QboTransactionType.PAYMENT, d.transactions.single { it.typeText == "Bill Payment (Check)" }.type)
        val deposit = d.transactions.single { it.typeText == "Deposit" }
        assertNull(deposit.name)
        assertNull(deposit.partyKind)
        assertEquals(listOf("2026-12-05", "2026-12-05"), d.transactions.take(2).map { it.date }) // newest first
    }

    @Test fun list_by_date_gives_the_same_transactions_and_ids() {
        val detail = reader.read(rows(QboDemoFiles.detailByAccount))
        val list = reader.read(CsvBankFileReader().rows(QboDemoFiles.listByDateCsv.toByteArray()))
        assertEquals("Transaction List by Date", list.reportTitle)
        assertEquals(detail.transactions.map { it.externalId }.toSet(), list.transactions.map { it.externalId }.toSet())
        val bill = list.transactions.single { it.typeText == "Bill" }
        assertEquals(setOf("Accounts Payable (A/P)", "Printing"), bill.lines.map { it.account }.toSet())
    }

    @Test fun two_identical_charges_on_one_day_stay_two() {
        val twice = QboDemoFiles.detailByAccount.toMutableList()
        val i = twice.indexOfFirst { it.getOrNull(4) == "Adobe" }
        twice.add(i + 1, twice[i])
        val j = twice.indexOfLast { it.getOrNull(4) == "Adobe" }
        twice.add(j + 1, twice[j])
        val d = reader.read(rows(twice))
        val adobe = d.transactions.filter { it.name == "Adobe" }
        assertEquals(2, adobe.size)
        adobe.forEach { assertEquals(2, it.lines.size) }
        assertEquals(2, adobe.map { it.externalId }.toSet().size)
    }

    @Test fun account_list_keeps_types_and_skips_the_footer() {
        val d = reader.read(rows(QboDemoFiles.accountList))
        assertEquals(7, d.accounts.size)
        val checking = d.accounts.single { it.name == CHECKING }
        assertEquals("Bank", checking.type)
        assertEquals("Checking", checking.detailType)
    }

    @Test fun vendor_list_keeps_email_and_phone() {
        val d = reader.read(rows(QboDemoFiles.vendorList))
        assertEquals(listOf("Adobe", "City Water Utility", "Print Pros"), d.vendors.map { it.name })
        assertEquals("orders@printpros.example", d.vendors.last().email)
        assertEquals("Phone: (555) 010-7788", d.vendors.last().phone)
    }

    /** Writes the demo files to app/build/qbo-demo, to copy to the phone's Download folder. */
    @Test fun writes_demo_files_for_the_phone() {
        val dir = File("build/qbo-demo").apply { mkdirs() }
        File(dir, "HarborLane_Transaction_Detail_by_Account.xlsx").writeBytes(QboDemoFiles.xlsx(QboDemoFiles.detailByAccount))
        File(dir, "HarborLane_Account_List.xlsx").writeBytes(QboDemoFiles.xlsx(QboDemoFiles.accountList))
        File(dir, "HarborLane_Vendor_Contact_List.xlsx").writeBytes(QboDemoFiles.xlsx(QboDemoFiles.vendorList))
        File(dir, "HarborLane_Transaction_List_by_Date.csv").writeText(QboDemoFiles.listByDateCsv)
        assertEquals(4, dir.listFiles()!!.count { it.name.startsWith("HarborLane_") })
    }
}
