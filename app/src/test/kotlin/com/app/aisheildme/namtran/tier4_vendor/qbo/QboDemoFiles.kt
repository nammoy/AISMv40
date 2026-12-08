package com.app.aisheildme.namtran.tier4_vendor.qbo

import com.app.aisheildme.namtran.tier4_vendor.xlsx.XlsxTestWriter
import java.time.LocalDate

/**
 * Made-up QuickBooks Online report exports for a fictional company, laid out as QuickBooks Online
 * exports them: company, report title and period on top, a header row, then (Transaction Detail by
 * Account) each account as a heading over its rows with a "Total for" row, and a basis footer.
 */
object QboDemoFiles {
    const val COMPANY = "Harbor Lane Studio LLC"
    const val CHECKING = "Chase Business Checking (8660)"
    private const val AP = "Accounts Payable (A/P)"
    private const val AR = "Accounts Receivable (A/R)"

    private fun d(m: Int, day: Int) = LocalDate.of(2026, m, day)

    /** Transaction Detail by Account: 7 transactions, each shown under both of its accounts. */
    val detailByAccount: List<List<Any?>> = listOf(
        listOf(COMPANY),
        listOf("Transaction Detail by Account"),
        listOf("November 1 - December 7, 2026"),
        listOf(),
        listOf("", "Date", "Transaction Type", "Num", "Name", "Memo/Description", "Split", "Amount", "Balance"),
        listOf(CHECKING),
        listOf("", d(12, 1), "Expense", "", "Adobe", "Creative Cloud", "Software & Subscriptions", -54.99, 4945.01),
        listOf("", d(12, 2), "Deposit", "", "", "Client deposit", "Services", 2500.00, 7445.01),
        listOf("", d(12, 3), "Check", "1042", "City Water Utility", "", "Utilities", -58.00, 7387.01),
        listOf("", d(12, 5), "Bill Payment (Check)", "1043", "Print Pros", "", AP, -320.00, 7067.01),
        listOf("", d(12, 5), "Payment", "", "Bayview Dental", "", AR, 1200.00, 8267.01),
        listOf("Total for $CHECKING", "", "", "", "", "", "", 3267.01, ""),
        listOf(AP),
        listOf("", d(11, 20), "Bill", "PP-88", "Print Pros", "Business cards", "Printing", 320.00, 320.00),
        listOf("", d(12, 5), "Bill Payment (Check)", "1043", "Print Pros", "", CHECKING, -320.00, 0.00),
        listOf("Total for $AP", "", "", "", "", "", "", 0.00, ""),
        listOf(AR),
        listOf("", d(11, 25), "Invoice", "1001", "Bayview Dental", "Brand refresh", "Services", 1200.00, 1200.00),
        listOf("", d(12, 5), "Payment", "", "Bayview Dental", "", CHECKING, -1200.00, 0.00),
        listOf("Total for $AR", "", "", "", "", "", "", 0.00, ""),
        listOf("Services"),
        listOf("", d(11, 25), "Invoice", "1001", "Bayview Dental", "Brand refresh", AR, 1200.00, 1200.00),
        listOf("", d(12, 2), "Deposit", "", "", "Client deposit", CHECKING, 2500.00, 3700.00),
        listOf("Total for Services", "", "", "", "", "", "", 3700.00, ""),
        listOf("Printing"),
        listOf("", d(11, 20), "Bill", "PP-88", "Print Pros", "Business cards", AP, 320.00, 320.00),
        listOf("Total for Printing", "", "", "", "", "", "", 320.00, ""),
        listOf("Software & Subscriptions"),
        listOf("", d(12, 1), "Expense", "", "Adobe", "Creative Cloud", CHECKING, 54.99, 54.99),
        listOf("Total for Software & Subscriptions", "", "", "", "", "", "", 54.99, ""),
        listOf("Utilities"),
        listOf("", d(12, 3), "Check", "1042", "City Water Utility", "", CHECKING, 58.00, 58.00),
        listOf("Total for Utilities", "", "", "", "", "", "", 58.00, ""),
        listOf("TOTAL", "", "", "", "", "", "", 7345.00, ""),
        listOf(),
        listOf("Accrual Basis Monday, December 7, 2026 09:15 AM GMT-08:00"),
    )

    /** Transaction List by Date for the same 7 transactions: one row each, the other side in Split (CSV text dates). */
    val listByDateCsv: String = """
        $COMPANY
        Transaction List by Date
        "November 1 - December 7, 2026"

        Date,Transaction Type,Num,Posting,Name,Memo/Description,Account,Split,Amount
        11/20/2026,Bill,PP-88,Yes,Print Pros,Business cards,$AP,Printing,320.00
        11/25/2026,Invoice,1001,Yes,Bayview Dental,Brand refresh,$AR,Services,1200.00
        12/01/2026,Expense,,Yes,Adobe,Creative Cloud,$CHECKING,Software & Subscriptions,-54.99
        12/02/2026,Deposit,,Yes,,Client deposit,$CHECKING,Services,2500.00
        12/03/2026,Check,1042,Yes,City Water Utility,,$CHECKING,Utilities,-58.00
        12/05/2026,Bill Payment (Check),1043,Yes,Print Pros,,$CHECKING,$AP,-320.00
        12/05/2026,Payment,,Yes,Bayview Dental,,$CHECKING,$AR,1200.00

        "Accrual Basis Monday, December 7, 2026 09:15 AM GMT-08:00"
    """.trimIndent() + "\n"

    val accountList: List<List<Any?>> = listOf(
        listOf(COMPANY),
        listOf("Account List"),
        listOf(),
        listOf("Account", "Type", "Detail type", "Description", "Balance"),
        listOf(CHECKING, "Bank", "Checking", "", 8267.01),
        listOf(AR, "Accounts receivable (A/R)", "Accounts Receivable (A/R)", "", 0),
        listOf(AP, "Accounts payable (A/P)", "Accounts Payable (A/P)", "", 0),
        listOf("Services", "Income", "Service/Fee Income", "", ""),
        listOf("Printing", "Expenses", "Office/General Administrative Expenses", "", ""),
        listOf("Software & Subscriptions", "Expenses", "Other Miscellaneous Service Cost", "", ""),
        listOf("Utilities", "Expenses", "Utilities", "", ""),
        listOf(),
        listOf("Monday, December 7, 2026 09:16 AM GMT-08:00"),
    )

    val vendorList: List<List<Any?>> = listOf(
        listOf(COMPANY),
        listOf("Vendor Contact List"),
        listOf(),
        listOf("Vendor", "Phone Numbers", "Email", "Full Name", "Billing Address"),
        listOf("Adobe", "", "billing@adobe.example", "", ""),
        listOf("City Water Utility", "Phone: (555) 010-2200", "", "", "100 Main St"),
        listOf("Print Pros", "Phone: (555) 010-7788", "orders@printpros.example", "Pat Lee", ""),
    )

    fun xlsx(rows: List<List<Any?>>): ByteArray = XlsxTestWriter.write(rows)
}
