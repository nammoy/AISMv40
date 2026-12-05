package com.app.aisheildme.namtran.tier3_negotiator.fileimport

import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAiStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier3_negotiator.fileimport.CsvLayoutAdvisor.Source
import com.app.aisheildme.namtran.tier3_negotiator.llm.FakeLlm
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmResult
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvAccount
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFileReader
import com.app.aisheildme.namtran.tier4_vendor.csv.DateOrder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gemini Nano's column suggestion for a CSV (a fake model here): used only when it reads the file at
 * least as well as the rules, checked against every row, and never trusted for the date order or for a
 * sign the balances disprove. Any failure falls back to the rules without throwing.
 */
class CsvLayoutAdvisorTest {

    private fun resource(name: String) =
        CsvBankFileReader().open(javaClass.getResource("/csv/$name")!!.readBytes(), name, requireGuess = false)

    private val unusual get() = resource("demo-unusual-headers.csv")

    private val unusualAnswer = """
        Here you go:
        ```json
        {"date":0,"post_date":null,"description":1,"category":2,"type":null,"memo":null,
         "amount":null,"debit":3,"credit":4,"balance":5,"status":null,"number":null,"money_out_positive":false}
        ```
    """.trimIndent()

    @Test fun rules_alone_read_the_unusual_file_badly() {
        val f = unusual
        assertEquals(0, f.headerRow) // found as a header although none of its names are known
        assertTrue(f.signature.startsWith("h:"))
        val check = f.check(f.guess)
        assertTrue(check.read < 6) // the rules take Outflow as the only amount column: the salary row is lost
    }

    @Test fun a_good_answer_is_used_and_reads_every_row() = runTest {
        val llm = FakeLlm(FakeLlm.text(unusualAnswer))
        val f = unusual
        val s = CsvLayoutAdvisor(llm, 1_000).suggest(f)

        assertEquals(Source.AI, s.source)
        val l = s.layout!!
        assertEquals(listOf(0, 1, 2, 3, 4, 5), listOf(l.date, l.description, l.category, l.debit, l.credit, l.balance))
        assertEquals(DateOrder.MDY, l.dateOrder)
        val check = f.check(l)
        assertEquals(6, check.read)
        assertEquals(1.0, check.balanceAgreement!!, 0.0)

        val a = f.toDraft(l, CsvAccount(BankAccountType.CHECKING, "6789")).accounts.single()
        assertEquals(1500.00, a.transactions.single { it.merchant == "ACME CORP PAYROLL" }.amount, 0.0)
        assertEquals(-42.10, a.transactions.single { it.merchant == "GREEN BASKET MARKT" }.amount, 0.0)
        assertEquals("Groceries", a.transactions.first().category)
        assertEquals(1958.75, a.balance!!, 0.0)
    }

    @Test fun the_prompt_has_the_names_and_at_most_five_sample_rows() = runTest {
        val llm = FakeLlm(FakeLlm.text(unusualAnswer))
        CsvLayoutAdvisor(llm, 1_000).suggest(unusual)
        val p = llm.prompts.single()
        assertTrue(p.contains("Booked On: 12/03/2026, 12/02/2026"))
        assertTrue(p.contains("Saldo: 1958.75"))
        assertTrue(p.contains("SUNRISE COFFEE")) // row 4
        assertTrue(p.contains("METRO TRANSIT")) // row 5
        assertFalse(p.contains("BOOKNOOK")) // row 6 is not sent
        assertEquals(0f, llm.temperatures.single())
    }

    @Test fun an_unreadable_reply_is_retried_once() = runTest {
        val llm = FakeLlm(FakeLlm.text("The date is the first column."), FakeLlm.text(unusualAnswer))
        val s = CsvLayoutAdvisor(llm, 1_000).suggest(unusual)
        assertEquals(Source.AI, s.source)
        assertEquals(2, llm.prompts.size)
        assertTrue(llm.prompts[1].contains("could not be used"))
    }

    @Test fun two_unreadable_replies_fall_back_to_the_rules() = runTest {
        val f = unusual
        val llm = FakeLlm(FakeLlm.text("{oops"), FakeLlm.text("""{"date":0}"""))
        val s = CsvLayoutAdvisor(llm, 1_000).suggest(f)
        assertEquals(Source.RULES, s.source)
        assertEquals(f.guess, s.layout)
        assertTrue(s.note.contains("rejected"))
    }

    @Test fun column_names_are_the_asked_for_answer() {
        val reply = """{"date":"Booked On","post_date":null,"description":"Counterparty","category":"Purpose","type":"null",
            "memo":null,"amount":null,"debit":"Outflow","credit":"inflow","balance":"Saldo","status":null,"number":null,"money_out_positive":false}"""
        val l = CsvLayoutAdvisor.parse(reply, unusual)!!
        assertEquals(listOf(0, 1, 2, 3, 4, 5), listOf(l.date, l.description, l.category, l.debit, l.credit, l.balance))
        assertNull(l.type)
    }

    @Test fun a_reply_with_both_amount_and_money_out_in_keeps_the_reading_that_reads_every_row() = runTest {
        // Gemini Nano's actual reply on the Pixel: Outflow named as both "amount" and "debit".
        val reply = """
            ```json
            {"date": "Booked On", "post_date": null, "description": "Counterparty", "category": "Purpose", "type": null,
             "memo": null, "amount": "Outflow", "debit": "Outflow", "credit": "Inflow", "balance": "Saldo",
             "status": null, "number": null, "money_out_positive": true}
            ```
        """.trimIndent()
        val f = unusual
        val s = CsvLayoutAdvisor(FakeLlm(FakeLlm.text(reply)), 1_000).suggest(f)
        assertEquals(Source.AI, s.source)
        val l = s.layout!!
        assertEquals(listOf(3, 4, null), listOf(l.debit, l.credit, l.amount))
        assertEquals(6, f.check(l).read)
    }

    @Test fun copied_sample_values_are_matched_back_to_their_column() {
        // What Gemini Nano actually replied on the Pixel: the columns' values instead of their names.
        val reply = """
            ```json
            {"date": ["12/03/2026","12/02/2026","12/01/2026","11/30/2026","11/29/2026"], "post_date": null,
             "description": ["GREEN BASKET MARKT","CITY WATER UTILITY","ACME CORP PAYROLL","SUNRISE COFFEE","METRO TRANSIT"],
             "category": ["Groceries","Utilities","Salary","Eating out","Travel"],
             "debit": [42.10, 58.00, 6.25, 25.00], "credit": [1500.00], "balance": [1958.75, 2000.85]}
            ```
        """.trimIndent()
        val l = CsvLayoutAdvisor.parse(reply, unusual)!!
        assertEquals(listOf(0, 1, 2, 3, 4, 5), listOf(l.date, l.description, l.category, l.debit, l.credit, l.balance))
    }

    @Test fun a_column_that_doesnt_exist_is_not_an_answer() {
        assertNull(CsvLayoutAdvisor.parse("""{"date":"Booked On","description":"Payee","amount":"Value"}""", unusual))
        assertNull(CsvLayoutAdvisor.parse("""{"date":0,"description":9,"amount":2}""", unusual))
        assertNull(CsvLayoutAdvisor.parse("""{"date":0,"description":1}""", unusual))
        assertNull(CsvLayoutAdvisor.parse("no json", unusual))
    }

    @Test fun an_answer_that_doesnt_read_the_file_is_not_used() = runTest {
        val f = unusual
        // Description on the Outflow column: numbers, not text.
        val wrong = """{"date":0,"description":3,"debit":3,"credit":4,"balance":5}"""
        val s = CsvLayoutAdvisor(FakeLlm(FakeLlm.text(wrong)), 1_000).suggest(f)
        assertEquals(Source.RULES, s.source)
        assertEquals(f.guess, s.layout)
    }

    @Test fun the_balances_correct_a_wrong_sign() = runTest {
        val f = resource("demo-checking.csv") // money out is negative, with a running balance
        val answer = """{"date":1,"description":2,"amount":3,"type":4,"balance":5,"money_out_positive":true}"""
        val s = CsvLayoutAdvisor(FakeLlm(FakeLlm.text(answer)), 1_000).suggest(f)
        assertEquals(Source.AI, s.source)
        assertFalse(s.layout!!.moneyOutPositive)
    }

    @Test fun the_date_order_comes_from_the_values_not_the_model() = runTest {
        val text = "Booked On,Counterparty,Value\n30/11/2026,SUNRISE COFFEE,-6.25\n29/11/2026,METRO TRANSIT,-25.00\n" +
            "28/11/2026,BOOKNOOK,-18.40\n"
        val f = CsvBankFileReader().open(text.toByteArray(), "export.csv", requireGuess = false)
        val s = CsvLayoutAdvisor(FakeLlm(FakeLlm.text("""{"date":0,"description":1,"amount":2}""")), 1_000).suggest(f)
        assertEquals(DateOrder.DMY, s.layout!!.dateOrder)
        assertEquals("2026-11-30", f.read(s.layout!!).transactions.first().date)
    }

    @Test fun nano_not_ready_or_slow_falls_back_without_throwing() = runTest {
        val f = unusual
        val unavailable = CsvLayoutAdvisor(FakeLlm(LlmResult.Unavailable(OnDeviceAiStatus.Downloadable)), 1_000).suggest(f)
        assertEquals(Source.RULES, unavailable.source)
        assertEquals(f.guess, unavailable.layout)
        assertTrue(unavailable.note.contains("isn't ready"))

        val slow = CsvLayoutAdvisor(FakeLlm(LlmResult.TimedOut(12_000)), 1_000).suggest(f)
        assertEquals(Source.RULES, slow.source)
        assertEquals(f.guess, slow.layout)
    }

    @Test fun a_file_neither_can_read_has_no_layout() = runTest {
        val f = CsvBankFileReader().open("Name,Email\nAda,a@example.com\nBob,b@example.com\n".toByteArray(), "people.csv", requireGuess = false)
        assertNull(f.guessOrNull)
        val s = CsvLayoutAdvisor(FakeLlm(FakeLlm.text("""{"date":0,"description":0,"amount":1}""")), 1_000).suggest(f)
        assertNull(s.layout)
    }

    @Test fun the_rules_win_when_they_read_more_rows() = runTest {
        // Nano takes the Note column as a status column, so the "pending" note drops a real row.
        val text = "Date,Description,Amount,Note\n12/05/2026,SUNRISE COFFEE,-6.25,\n12/04/2026,METRO TRANSIT,-25.00,pending\n" +
            "12/03/2026,BOOKNOOK,-18.40,\n12/02/2026,CITY WATER,-58.00,\n12/01/2026,ACME PAYROLL,1500.00,\n"
        val f = CsvBankFileReader().open(text.toByteArray(), "export.csv", requireGuess = false)
        val answer = """{"date":0,"description":1,"amount":2,"status":3}"""
        val s = CsvLayoutAdvisor(FakeLlm(FakeLlm.text(answer)), 1_000).suggest(f)
        assertEquals(Source.RULES, s.source)
        assertEquals(5, f.check(s.layout!!).read)
    }
}
