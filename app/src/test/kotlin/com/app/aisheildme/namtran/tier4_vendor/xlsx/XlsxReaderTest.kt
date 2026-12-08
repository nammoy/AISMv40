package com.app.aisheildme.namtran.tier4_vendor.xlsx

import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFileReader
import com.app.aisheildme.namtran.tier4_vendor.ofx.BankFileException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The on-phone .xlsx reader: text, numbers, dates and gaps come out as a CSV's rows would. */
class XlsxReaderTest {

    @Test fun text_numbers_dates_and_gaps() {
        val bytes = XlsxTestWriter.write(
            listOf(
                listOf("Date", "Description", "Amount"),
                listOf(LocalDate.of(2026, 12, 3), "GREEN BASKET & DELI", -42.1),
                listOf(LocalDate.of(2026, 12, 2), null, 1500),
                listOf(null, null, null, "far right"),
            ),
        )
        val rows = XlsxReader().rows(bytes, "x.xlsx")
        assertEquals(listOf("Date", "Description", "Amount"), rows[0])
        assertEquals(listOf("2026-12-03", "GREEN BASKET & DELI", "-42.1"), rows[1])
        assertEquals(listOf("2026-12-02", "", "1500"), rows[2])
        assertEquals(listOf("", "", "", "far right"), rows[3])
    }

    @Test fun a_bank_excel_download_now_opens_like_a_csv() {
        val bytes = XlsxTestWriter.write(
            listOf(
                listOf("Posting Date", "Description", "Amount", "Balance"),
                listOf(LocalDate.of(2026, 12, 3), "COFFEE", -4.5, 95.5),
                listOf(LocalDate.of(2026, 12, 2), "PAYROLL", 100, 100),
            ),
        )
        val f = CsvBankFileReader().open(bytes, "Chase8660_Activity.xlsx")
        val t = f.read(f.guess).transactions
        assertEquals(listOf("2026-12-03", "2026-12-02"), t.map { it.date })
        assertEquals(listOf(-4.5, 100.0), t.map { it.amount })
    }

    @Test fun a_doctype_is_refused() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("xl/workbook.xml"))
            z.write("""<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><workbook>&e;</workbook>""".toByteArray())
            z.closeEntry()
        }
        try {
            XlsxReader().rows(out.toByteArray(), "evil.xlsx")
            fail("expected a refusal")
        } catch (e: BankFileException) {
            assertTrue(e.message!!.contains("DOCTYPE"))
        }
    }

    @Test fun a_damaged_file_is_refused_with_a_message() {
        try {
            XlsxReader().rows(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 9, 9), "broken.xlsx")
            fail("expected a refusal")
        } catch (e: BankFileException) {
            assertTrue(e.message!!.contains("Excel"))
        }
    }
}
