package com.app.aisheildme.namtran.tier4_vendor.csv

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier4_vendor.ofx.BankFileException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The CSV reader on the layouts banks actually use (made-up rows): the guess of each column, the date
 * order and the sign, then the draft it makes. Every layout here is read with no help from the user.
 */
class CsvBankFileReaderTest {

    private fun open(text: String, name: String = "export.csv") = CsvBankFileReader().open(text.toByteArray(), name)
    private fun resource(name: String) = CsvBankFileReader().open(javaClass.getResource("/csv/$name")!!.readBytes(), name)
    private val checking = CsvAccount(BankAccountType.CHECKING, "6789")
    private val card = CsvAccount(BankAccountType.CREDIT_CARD, "4321")

    @Test fun checking_layout_with_details_type_and_balance_columns() {
        val f = resource("demo-checking.csv")
        val g = f.guess
        assertEquals(listOf(1, 2, 3, 5, 4), listOf(g.date, g.description, g.amount, g.balance, g.type))
        assertEquals(DateOrder.MDY, g.dateOrder)
        assertFalse(g.moneyOutPositive)

        val draft = f.toDraft(g, checking)
        assertEquals("CSV", draft.format)
        val a = draft.accounts.single()
        assertEquals(4, a.transactions.size)
        assertEquals("2026-12-03", a.transactions.first().date) // newest first
        // The balance after the newest row, from a newest-first file.
        assertEquals(7381.11, a.balance!!, 0.0)
        assertEquals("2026-12-03", a.balanceAsOf)
        assertEquals("2026-11-28" to "2026-12-03", a.startDate to a.endDate)
        val byName = a.transactions.associateBy { it.description }
        assertEquals(BankTransactionType.CREDIT, byName.getValue("ACME CORP PAYROLL").type)
        assertEquals(BankTransactionType.FEE, byName.getValue("MONTHLY SERVICE FEE").type)
        assertEquals(-42.10, byName.getValue("GREEN BASKET MARKT & DELI").amount, 0.0)
        assertTrue(a.transactions.all { it.externalId.startsWith("csv:") })
    }

    @Test fun card_export_with_purchases_shown_positive_is_flipped() {
        val f = resource("demo-card.csv")
        assertTrue(f.guess.moneyOutPositive)
        assertEquals("4321", f.numberHint(f.guess))
        val a = f.toDraft(f.guess, card).accounts.single()
        val byName = a.transactions.associateBy { it.description }
        assertEquals(-64.30, byName.getValue("TRADER JOE'S #123, SPRINGFIELD").amount, 0.0) // quoted comma kept in one cell
        val payment = byName.getValue("AUTOPAY PAYMENT - THANK YOU")
        assertEquals(97.40, payment.amount, 0.0)
        assertEquals(BankTransactionType.PAYMENT, payment.type)
        assertNull("no balance column and none typed", a.balance)
        // The card member's name is never taken for the account number.
        assertNotEquals(f.guess.number, 2)
    }

    @Test fun a_typed_balance_is_used_when_the_file_has_none() {
        val f = resource("demo-card.csv")
        val a = f.toDraft(f.guess, card.copy(balance = -194.04)).accounts.single()
        assertEquals(-194.04, a.balance!!, 0.0)
        assertEquals("2026-12-03", a.balanceAsOf)
    }

    @Test fun separate_debit_and_credit_columns_with_card_number() {
        val f = open(
            """
            Transaction Date,Posted Date,Card No.,Description,Category,Debit,Credit
            2026-11-28,2026-11-29,1234,CORNER COFFEE,Dining,4.50,
            2026-11-27,2026-11-28,1234,CAPITAL ONE MOBILE PYMT,Payment/Credit,,250.00
            2026-11-25,2026-11-26,1234,FUEL STOP 22,Gas/Automotive,38.17,
            """.trimIndent(),
        )
        val g = f.guess
        assertEquals(0 to 1, g.date to g.postDate) // purchase date, and the posted date kept too
        assertEquals(4, g.category)
        assertEquals(DateOrder.YMD, g.dateOrder)
        assertNull(g.amount)
        assertEquals(5 to 6, g.debit to g.credit)
        assertEquals("1234", f.numberHint(g))
        val amounts = f.read(g).transactions.associate { it.description to it.amount }
        assertEquals(mapOf("CORNER COFFEE" to -4.50, "CAPITAL ONE MOBILE PYMT" to 250.00, "FUEL STOP 22" to -38.17), amounts)
    }

    @Test fun chase_card_layout_keeps_both_dates_the_category_and_the_type_word() {
        val f = open(
            """
            Transaction Date,Post Date,Description,Category,Type,Amount,Memo
            11/28/2026,11/29/2026,CORNER COFFEE,Food & Drink,Sale,-4.50,
            11/27/2026,11/27/2026,AUTOMATIC PAYMENT - THANK,,Payment,250.00,
            11/25/2026,11/26/2026,HARDWARE BARN,Home,Sale,-38.17,
            11/24/2026,11/25/2026,HARDWARE BARN,Home,Return,12.00,
            """.trimIndent(),
            name = "Harbor1214_Activity_20261204.csv",
        )
        val g = f.guess
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6), listOf(g.date, g.postDate, g.description, g.category, g.type, g.amount, g.memo))
        assertFalse(g.moneyOutPositive)
        assertEquals("1214", f.numberHint(g)) // from the file name: no number column
        val byDate = f.read(g).transactions.associateBy { it.date }
        val coffee = byDate.getValue("2026-11-28")
        assertEquals(Triple("2026-11-29", "Food & Drink", "Sale"), Triple(coffee.postedDate, coffee.category, coffee.bankType))
        assertEquals(BankTransactionType.DEBIT, coffee.type)
        assertEquals(BankTransactionType.PAYMENT, byDate.getValue("2026-11-27").type)
        assertNull(byDate.getValue("2026-11-27").category)
        assertEquals(BankTransactionType.CREDIT, byDate.getValue("2026-11-24").type) // a return is money back
    }

    @Test fun quickbooks_bank_page_export_keeps_payee_category_purpose_and_spots_transfers() {
        val f = resource("demo-quickbooks-bank.csv")
        val g = f.guess
        assertEquals(listOf("Date", "Bank description", "Spent", "Received", "From/To", "Purpose", "Match/Categorize"), f.columnNames)
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6), listOf(g.date, g.description, g.debit, g.credit, g.payee, g.purpose, g.category))
        val ts = f.read(g).transactions
        assertEquals(5, ts.size)
        val byName = ts.associateBy { it.description }
        with(byName.getValue("Corner Bistro")) {
            assertEquals(-14.83, amount, 0.0)
            assertEquals("Meals", category)
            assertEquals(BankAccountUse.BUSINESS, purpose)
            assertEquals(BankTransactionType.DEBIT, type)
        }
        assertEquals("No From/To: the bank's description is the payee", "North Field Studio", byName.getValue("North Field Studio").merchant)
        assertEquals("From/To is the payee", "Grocer Co", byName.getValue("Grocer Co #12").merchant)
        assertNull("No Purpose: follows the account", byName.getValue("Grocer Co #12").purpose)
        assertEquals(BankAccountUse.PERSONAL, byName.getValue("Stream Plus").purpose)
        with(byName.getValue("Payment Thank You")) {
            assertEquals(1250.0, amount, 0.0)
            assertEquals("Filed under one of the user's accounts: a transfer, not income or spending", BankTransactionType.TRANSFER, type)
        }
    }
    @Test fun ids_come_from_the_posted_date_so_an_earlier_import_matches() {
        val text = "Transaction Date,Post Date,Description,Amount\n11/28/2026,11/29/2026,CORNER COFFEE,-4.50\n11/27/2026,11/28/2026,BUS,-2.75\n"
        val f = open(text)
        // As the first 2.1b build read it: the post date as the only date.
        val before = f.read(f.guess.copy(date = 1, postDate = null)).transactions.map { it.externalId }
        assertEquals(before, f.read(f.guess).transactions.map { it.externalId })
    }

    @Test fun summary_lines_above_the_header_and_an_oldest_first_file() {
        val f = open(
            """
            Description,,Summary Amt.
            Beginning balance as of 11/01/2026,,"1,000.00"
            Ending balance as of 11/30/2026,,"1,125.00"

            Date,Description,Amount,Running Bal.
            11/01/2026,Beginning balance as of 11/01/2026,,"1,000.00"
            11/05/2026,"PAYROLL DEPOSIT","200.00","1,200.00"
            11/30/2026,"GROCERY OUTLET","-50.00","1,150.00"
            11/30/2026,"PARKING","-25.00","1,125.00"
            """.trimIndent(),
        )
        assertEquals(3, f.headerRow) // blank lines are dropped
        assertEquals(3, f.guess.balance)
        val a = f.toDraft(f.guess, checking).accounts.single()
        assertEquals(3, a.transactions.size)
        // Oldest first: the balance after the newest day is its last row.
        assertEquals(1125.00, a.balance!!, 0.0)
        val draft = f.toDraft(f.guess, checking)
        assertEquals(mapOf("rows that couldn't be read" to 1), draft.skipped)
    }

    @Test fun a_file_with_no_header() {
        val f = open(
            """
            "11/30/2026","-12.50","*","","PURCHASE AUTHORIZED ON 11/29 SUNNY DELI CARD 1234"
            "11/29/2026","1500.00","*","","DIRECT DEPOSIT ACME CORP"
            "11/28/2026","-80.00","*","","PURCHASE AUTHORIZED ON 11/27 HARDWARE BARN CARD 1234"
            """.trimIndent(),
        )
        assertEquals(-1, f.headerRow)
        val g = f.guess
        assertEquals(listOf(0, 1, 4), listOf(g.date, g.amount, g.description))
        assertFalse(g.moneyOutPositive)
        assertEquals(3, f.read(g).transactions.size)
        assertTrue(f.columnNames[0].startsWith("Column 1 (e.g. 11/30/2026"))
    }

    @Test fun day_first_dates_semicolons_and_decimal_commas() {
        val f = open(
            """
            Date;Description;Amount;Balance
            30/11/2026;Supermarket;-1.234,56;10.000,00
            02/11/2026;Salary;3.000,00;11.234,56
            """.trimIndent(),
        )
        assertEquals(DateOrder.DMY, f.guess.dateOrder)
        val t = f.read(f.guess).transactions
        assertEquals(listOf("2026-11-30", "2026-11-02"), t.map { it.date })
        assertEquals(listOf(-1234.56, 3000.00), t.map { it.amount })
    }

    @Test fun pending_rows_are_left_out() {
        val f = open(
            """
            Status,Date,Description,Debit,Credit
            Pending,11/30/2026,"ONLINE STORE",19.99,
            Cleared,11/29/2026,"BOOKSHOP",12.00,
            Cleared,11/28/2026,"REFUND BOOKSHOP",,12.00
            """.trimIndent(),
        )
        val r = f.read(f.guess)
        assertEquals(2, r.transactions.size)
        assertEquals(1, r.pending)
        assertEquals(mapOf("pending transactions" to 1), f.toDraft(f.guess, checking).skipped)
    }

    @Test fun the_same_file_gives_the_same_ids_and_identical_charges_both_stay() {
        val text = "Date,Description,Amount\n11/30/2026,BUS FARE,-2.75\n11/30/2026,BUS FARE,-2.75\n11/29/2026,BUS FARE,-2.75\n"
        val first = open(text).read(open(text).guess).transactions.map { it.externalId }
        val again = open(text).read(open(text).guess).transactions.map { it.externalId }
        assertEquals(first, again)
        assertEquals(3, first.toSet().size)
        assertTrue(first[1].endsWith("#2"))
    }

    @Test fun signature_follows_the_header_names_not_the_rows() {
        val a = open("Date,Description,Amount\n11/30/2026,A,-1.00\n")
        val b = open("Date,Description,Amount\n10/01/2026,B,-9.00\n11/02/2026,C,-3.00\n")
        val c = open("Date,Payee,Amount\n11/30/2026,A,-1.00\n")
        assertEquals(a.signature, b.signature)
        assertNotEquals(a.signature, c.signature)
    }

    @Test fun a_layout_round_trips_as_json_and_checks_its_columns() {
        val layout = CsvLayout(date = 1, description = 2, debit = 5, credit = 6, dateOrder = DateOrder.YMD, number = 2)
        val json = Json.encodeToString(CsvLayout.serializer(), layout)
        assertEquals(layout, Json.decodeFromString(CsvLayout.serializer(), json))
        assertTrue(layout.fits(7))
        assertFalse(layout.fits(6))
    }

    @Test fun amounts() {
        val cases = mapOf(
            "$1,234.56" to 1234.56, "-5.00" to -5.0, "(5.00)" to -5.0, "$-5.00" to -5.0, "-$5.00" to -5.0,
            "5.00 DR" to -5.0, "5.00 CR" to 5.0, "1.234,56" to 1234.56, "1,234" to 1234.0, "+15.49" to 15.49, "5-" to -5.0,
        )
        cases.forEach { (text, value) -> assertEquals(text, value, CsvBankFileReader.amount(text)!!, 0.0) }
        listOf("", "abc", "11/30/2026", "12:30", "*").forEach { assertNull(it, CsvBankFileReader.amount(it)) }
    }

    @Test fun dates() {
        val md = DateOrder.MDY
        assertEquals("2026-11-30", CsvBankFileReader.date("11/30/2026", md))
        assertEquals("2026-11-30", CsvBankFileReader.date("11/30/26", md))
        assertEquals("2026-11-30", CsvBankFileReader.date("30/11/2026", DateOrder.DMY))
        assertEquals("2026-11-30", CsvBankFileReader.date("2026-11-30", md))
        assertEquals("2026-11-30", CsvBankFileReader.date("20261130", md))
        assertEquals("2026-11-30", CsvBankFileReader.date("Nov 30, 2026", md))
        assertEquals("2026-11-30", CsvBankFileReader.date("30-Nov-2026", md))
        assertEquals("2026-11-30", CsvBankFileReader.date("11/30/2026 12:00:00 AM", md))
        assertNull(CsvBankFileReader.date("13/45/2026", md))
        assertNull(CsvBankFileReader.date("Total", md))
    }

    @Test fun files_that_are_not_a_bank_csv_say_why() {
        fun message(bytes: ByteArray, name: String) =
            try { CsvBankFileReader().open(bytes, name); fail("should not open"); "" } catch (e: BankFileException) { e.message!! }
        assertTrue(message(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4), "x.xlsx").contains("Excel"))
        assertTrue(message("OFXHEADER:100\n<OFX></OFX>".toByteArray(), "x.qfx").contains("OFX"))
        assertTrue(message("Name,Email\nAda,a@example.com\nBob,b@example.com\n".toByteArray(), "people.csv").contains("No date and amount"))
    }

    @Test fun bank_name_from_the_file_name() {
        assertEquals("Chase", CsvBankFileReader.institutionFromFileName("Chase1234_Activity_20261130.CSV"))
        assertNull(CsvBankFileReader.institutionFromFileName("export.csv"))
        assertNull(CsvBankFileReader.institutionFromFileName("transactions (3).csv"))
    }
}
