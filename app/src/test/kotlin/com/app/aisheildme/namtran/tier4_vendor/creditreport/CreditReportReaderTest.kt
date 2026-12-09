package com.app.aisheildme.namtran.tier4_vendor.creditreport

import com.app.aisheildme.namtran.tier2_vault.credit.CreditReports
import com.app.aisheildme.namtran.tier2_vault.credit.CreditScores
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditAccountStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditAccountTypeName
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditBureauName
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InquiryType
import com.app.aisheildme.namtran.tier4_vendor.pdf.PdfText
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate

/**
 * Credit report import (2.1e) on a made-up report in Experian's printable layout (resources
 * creditreport/demo-experian.txt): every name, number and amount in it is invented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CreditReportReaderTest {

    private val text by lazy { javaClass.getResource("/creditreport/demo-experian.txt")!!.readText() }
    private val today = LocalDate.parse("2026-12-08")
    private fun draft(t: String = text) = CreditReportReader.read(t, "CreditReport.pdf", today)

    private lateinit var db: AppDatabase
    private var userId = 0L

    @Before fun setUp() = runTest {
        db = newVaultDb()
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "Lovelace"))
    }

    @After fun tearDown() = db.close()

    // ---- Reading ----

    @Test fun the_bureau_and_report_date_come_from_the_report() {
        val d = draft()
        assertEquals(CreditBureauName.EXPERIAN, d.bureau)
        assertEquals("2026-12-01", d.reportDate)
        assertTrue(d.reportDateFound)
    }

    @Test fun two_column_account_blocks_are_read_by_their_labels() {
        val a = draft().accounts
        assertEquals(5, a.size)
        val card = a[0]
        assertEquals("HARBOR BANK CARD", card.creditor)
        assertEquals("411111XXXXXX", card.maskedNumber)
        assertEquals(CreditAccountTypeName.CREDIT_CARD, card.type)
        assertEquals(CreditAccountStatus.OPEN, card.status)
        assertEquals("Open/Never late.", card.statusText)
        assertEquals("2015-03-15", card.opened)
        assertEquals(5000.0, card.creditLimit!!, 0.0)
        assertEquals("Highest balance is not the balance", 1000.0, card.balance!!, 0.0)
        assertEquals(35.0, card.monthlyPayment!!, 0.0)
        assertEquals("Balance updated is when it was reported", "2026-11-20", card.lastReported)
        assertEquals("Same creditor and masked number: kept apart", "HARBOR BANK CARD (2)", a[1].creditor)
    }

    @Test fun loans_late_accounts_and_closed_accounts_get_their_type_and_status() {
        val a = draft().accounts.associateBy { it.creditor }
        val auto = a.getValue("LAKESIDE AUTO")
        assertEquals(CreditAccountTypeName.AUTO_LOAN, auto.type)
        assertEquals(CreditAccountStatus.DELINQUENT, auto.status)
        assertNull("A loan's original balance is not a credit limit", auto.creditLimit)
        assertEquals(410.0, auto.monthlyPayment!!, 0.0)

        val store = a.getValue("CORNER STORE CARD")
        assertEquals(CreditAccountStatus.CLOSED, store.status)
        assertEquals(CreditAccountTypeName.CREDIT_CARD, store.type)
        assertEquals("No closing date given: when its status last changed", "2024-04-01", store.closed)
        assertNull("A dash is no balance", store.balance)
        assertEquals("A number shown in full keeps only its last 4", "****1234", store.maskedNumber)
        assertEquals("XXXX", a.getValue("OLD MILL BANK").maskedNumber)
    }

    @Test fun inquiries_are_the_named_lenders_with_their_dates_not_addresses_or_record_dates() {
        val i = draft().inquiries
        assertEquals(listOf("MAPLE CREDIT UNION" to "2026-03-03", "RIVER AUTO FINANCE" to "2026-01-12"), i.map { it.requester to it.date })
        assertTrue(i.all { it.type == InquiryType.HARD })
    }

    @Test fun every_score_version_is_read_with_its_own_range() {
        val s = draft().scores.associateBy { it.modelVersion }
        assertEquals(setOf("8", "Bankcard 8", "3"), s.keys)
        assertEquals(742L, s.getValue("8").value)
        assertEquals(751L, s.getValue("Bankcard 8").value)
        assertEquals(250L to 900L, s.getValue("Bankcard 8").let { it.min to it.max })
        assertEquals("The range band 670 - 739 is not the score", 728L, s.getValue("3").value)
        assertTrue(s.values.all { it.date == "2026-12-01" && it.modelName == "FICO" })
    }

    @Test fun page_headers_and_footers_are_ignored_and_a_text_less_file_is_refused() {
        assertFalse(draft().accounts.any { it.creditor.contains("Prepared", true) || it.creditor.contains("http") })
        listOf("", "Hello, this is a letter.\nNothing to see.").forEach {
            try {
                draft(it)
                fail("should refuse")
            } catch (e: CreditReportException) {
                // expected
            }
        }
    }

    // ---- The PDF itself ----

    @Test fun the_text_read_back_from_a_pdf_gives_the_same_report() {
        val pdf = demoPdf()
        File("build/credit-demo").apply { mkdirs() }.resolve("demo-experian.pdf").writeBytes(pdf) // for the phone's Download folder
        val fromPdf = CreditReportReader.read(PdfText.extract(RuntimeEnvironment.getApplication(), pdf), "demo-experian.pdf", today)
        val fromText = draft()
        assertEquals(fromText.accounts.map { it.creditor to it.balance }, fromPdf.accounts.map { it.creditor to it.balance })
        assertEquals(fromText.inquiries, fromPdf.inquiries)
        assertEquals(fromText.scores, fromPdf.scores)
    }

    @Test fun a_file_that_is_not_a_pdf_is_refused_with_a_plain_reason() {
        try {
            PdfText.extract(RuntimeEnvironment.getApplication(), "not a pdf".toByteArray())
            fail("should refuse")
        } catch (e: CreditReportException) {
            assertTrue(e.message!!.contains("PDF"))
        }
    }

    /** The demo text as a PDF, one page per "n/9" footer, in Helvetica (Latin-1 only). */
    private fun demoPdf(): ByteArray {
        PDFBoxResourceLoader.init(RuntimeEnvironment.getApplication())
        val pages = text.replace("®", "").split(Regex("""(?<=\d/9)\n""")).filter { it.isNotBlank() }
        return PDDocument().use { doc ->
            pages.forEach { pageText ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { s ->
                    s.beginText()
                    s.setFont(PDType1Font.HELVETICA, 8f)
                    s.setLeading(10f)
                    s.newLineAtOffset(36f, 760f)
                    pageText.lines().forEach { line -> s.showText(line.replace(Regex("""[^\x20-\x7E]"""), " ")); s.newLine() }
                    s.endText()
                }
            }
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
    }

    // ---- Saving ----

    @Test fun saving_keeps_accounts_inquiries_and_adds_the_scores_to_the_history() = runTest {
        val reports = CreditReports(db)
        val saved = reports.save(userId, draft())
        assertEquals(CreditReports.Saved(accounts = 5, inquiries = 2, scores = 3, replaced = false), saved)

        val row = reports.reports(userId).single()
        assertEquals(CreditBureauName.EXPERIAN to "2026-12-01", row.bureau_name to row.report_date)
        assertEquals(3, row.open_accounts)
        assertEquals("CreditReport.pdf", row.report_reference_id)
        val accounts = reports.accounts(userId, row.credit_report_snapshot_id)
        assertEquals("Open first, largest balance first", "LAKESIDE AUTO", accounts.first().creditor_name)

        val scores = CreditScores(db).scores(userId)
        assertEquals(setOf("FICO 8", "FICO Bankcard 8", "FICO 3"), scores.map { it.modelLabel }.toSet())
        assertTrue(scores.all { it.source_reference == "Experian report" })
    }

    @Test fun the_same_report_again_replaces_it_and_only_the_owner_sees_or_deletes_it() = runTest {
        val reports = CreditReports(db)
        reports.save(userId, draft())
        assertTrue(reports.save(userId, draft()).replaced)
        assertEquals(1, reports.reports(userId).size)
        assertEquals(5, reports.reports(userId).single().accounts)
        assertEquals("Scores are not doubled", 3, CreditScores(db).scores(userId).size)

        val other = db.coreDao().insertUser(IndividualUserEntity(first_name = "Grace", last_name = "Hopper"))
        val id = reports.reports(userId).single().credit_report_snapshot_id
        assertTrue(reports.reports(other).isEmpty())
        assertTrue(reports.accounts(other, id).isEmpty())
        assertFalse(reports.delete(other, id))
        assertTrue(reports.delete(userId, id))
        assertTrue(reports.reports(userId).isEmpty())
        assertEquals("Scores stay in the history", 3, CreditScores(db).scores(userId).size)
    }
}
