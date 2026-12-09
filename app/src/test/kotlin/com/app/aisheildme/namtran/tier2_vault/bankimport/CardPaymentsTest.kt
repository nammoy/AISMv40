package com.app.aisheildme.namtran.tier2_vault.bankimport

import com.app.aisheildme.namtran.tier2_vault.bankimport.CardPayments.Status
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** The card payment check on made-up checking and card rows. */
class CardPaymentsTest {

    private var nextId = 1L
    private fun row(account: Long, date: String, amount: Double, text: String, type: BankTransactionType = if (amount < 0) BankTransactionType.DEBIT else BankTransactionType.CREDIT) =
        BankTransactionRow(
            banking_transaction_id = nextId++, bank_account_id = account,
            account_name = if (account == CHECKING) "Everyday checking" else "Rewards card",
            account_type = if (account == CHECKING) BankAccountType.CHECKING else BankAccountType.CREDIT_CARD,
            transaction_date = date, transaction_type = type, description = text, amount = amount, merchant_name = null,
        )

    private val purchases = listOf(
        row(CARD, "2026-09-28", -100.00, "BOOK NOOK"),
        row(CARD, "2026-10-10", -50.00, "CORNER CAFE"),
        row(CARD, "2026-10-12", 10.00, "CORNER CAFE"), // a return
        row(CARD, "2026-10-30", -75.25, "GAS STOP"), // next cycle
    )
    private val payments = listOf(
        row(CARD, "2026-11-20", 140.00, "AUTOMATIC PAYMENT - THANK"),
        row(CHECKING, "2026-11-23", -140.00, "CHASE CREDIT CRD AUTOPAY"),
        row(CHECKING, "2026-11-30", -15.00, "CHASE CREDIT CRD AUTOPAY"), // another card, not imported
        row(CHECKING, "2026-11-05", -499.49, "Online Payment 31092604746 To Au"), // not a card payment
    )

    private fun check(closingDay: Int?, rows: List<BankTransactionRow> = purchases + payments) =
        CardPayments.check(listOf(CardPayments.Card(CARD, "Rewards card", closingDay)), rows)

    @Test fun each_payment_from_checking_is_paired_with_the_cards_side_by_amount_within_a_few_days() {
        val t = check(closingDay = null).transfers
        assertEquals(2, t.size)
        val paired = t.single { it.amount == 140.0 }
        assertEquals("2026-11-23" to "2026-11-20", paired.bankDate to paired.cardDate)
        assertEquals("Everyday checking" to "Rewards card", paired.bankAccount to paired.card)
        assertNull("To a card not imported", t.single { it.amount == 15.0 }.card)
    }

    @Test fun without_a_closing_day_there_are_no_statements() {
        assertEquals(emptyList<CardPayments.Statement>(), check(closingDay = null).statements)
    }

    @Test fun a_statement_paid_in_full_matches_its_purchases_less_returns() {
        val st = check(closingDay = 27).statements.single()
        assertEquals("2026-09-28" to "2026-10-27", st.cycleStart to st.closing)
        assertEquals(
            "A match to the cent counts even when the cycle's first days had no purchases",
            Status.MATCHES, check(27, purchases.map { if (it.description == "BOOK NOOK") it.copy(transaction_date = "2026-10-01") else it } + payments).statements.single().status,
        )
        assertEquals(140.0, st.charges, 0.0)
        assertEquals(140.0, st.paid, 0.0)
        assertEquals(Status.MATCHES, st.status)
        assertEquals("Everyday checking", st.payments.single().bankAccount)
    }

    @Test fun a_partial_payment_differs_and_a_cycle_before_the_first_transaction_cant_be_checked() {
        val short = purchases + payments.map { if (it.amount == 140.0) it.copy(amount = 100.0) else it }
        val st = check(closingDay = 27, short).statements.single()
        assertEquals(Status.DIFFERS, st.status)
        assertEquals(-40.0, st.difference, 0.0)

        val late = check(closingDay = 27, purchases.drop(1) + payments).statements.single()
        assertEquals(Status.PARTLY_IMPORTED, late.status)
        assertEquals("2026-10-10", late.importedFrom)
    }

    @Test fun the_closing_before_a_date_uses_the_months_last_day_when_shorter() {
        assertEquals(LocalDate.parse("2026-10-27"), CardPayments.closingBefore(LocalDate.parse("2026-11-20"), 27))
        assertEquals(LocalDate.parse("2026-11-27"), CardPayments.closingBefore(LocalDate.parse("2026-11-28"), 27))
        assertEquals("Strictly before", LocalDate.parse("2026-10-27"), CardPayments.closingBefore(LocalDate.parse("2026-11-27"), 27))
        assertEquals(LocalDate.parse("2026-02-28"), CardPayments.closingBefore(LocalDate.parse("2026-03-10"), 31))
    }

    private companion object {
        const val CHECKING = 1L
        const val CARD = 2L
    }
}
