package com.app.aisheildme.namtran.tier3_negotiator.agents.banking

import com.app.aisheildme.namtran.tier2_vault.bankimport.BankTransactionRules
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import com.app.aisheildme.namtran.tier2_vault.gateway.BankingVault
import com.app.aisheildme.namtran.tier3_negotiator.agents.TimeRange
import com.app.aisheildme.namtran.tier3_negotiator.agents.TimeRanges
import com.app.aisheildme.namtran.tier3_negotiator.router.Slot
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import com.app.aisheildme.namtran.tier3_negotiator.tools.ToolCall
import com.app.aisheildme.namtran.tier3_negotiator.tools.ToolResult
import java.text.NumberFormat
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Currency
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs

/**
 * The Banking agent's vault reads (step 2.1). Each one is described by a `tool_registry` row in
 * assets/agent_config/agents/banking.json and bound in Hilt under its [BankingTools] key.
 *
 * Like the health tools, answers are built from the records with fixed templates (exact, instant,
 * no model needed), and every read goes through [ConsentedBankingReads]. Amounts are signed in the
 * vault (money out is negative); answers say "spent" or "you owe" instead of showing minus signs.
 */
object BankingTools {
    const val ACCOUNTS = "vault.banking.accounts"
    const val SPENDING = "vault.banking.spending"
    const val SUBSCRIPTIONS = "vault.banking.subscriptions"
    const val CHARGES = "vault.banking.charges"

    /** Every banking tool by key, as Hilt binds them (for tests that build agents by hand). */
    fun all(vault: BankingVault, clock: Clock): Map<String, AgentTool> = mapOf(
        ACCOUNTS to AccountsTool(vault),
        SPENDING to SpendingTool(vault, clock),
        SUBSCRIPTIONS to SubscriptionsTool(vault, clock),
        CHARGES to ChargesTool(vault, clock),
    )
}

private fun ToolCall.reads(vault: BankingVault) = ConsentedBankingReads(vault, consent, userId)

/** Open accounts with bank and balance; closed accounts are counted but not listed. */
class AccountsTool @Inject constructor(private val vault: BankingVault) : AgentTool {
    override suspend fun invoke(call: ToolCall): ToolResult {
        val whose = call.whose(Whose.ALL)
        val all = call.reads(vault).accounts().filter { whose.includes(it.account_use) }
        val open = all.filter { it.closed_date == null }
        if (open.isEmpty()) {
            return ToolResult("Your vault has no open ${whose.adjective}bank accounts." + if (whose == Whose.BUSINESS) BUSINESS_HINT else "", 0, ACCOUNT)
        }
        val text = buildString {
            append(if (open.size == 1) "You have 1 open ${whose.adjective}account:" else "You have ${open.size} open ${whose.adjective}accounts:")
            open.forEach { append("\n• ").append(describe(it)) }
            val cash = open.filter { it.account_type in CASH && it.currency_code == USD }
            if (cash.size > 1) append("\nTotal in checking and savings: ").append(money(cash.sumOf { it.balance })).append(".")
            val closed = all.size - open.size
            if (closed > 0) append("\n($closed closed ${if (closed == 1) "account" else "accounts"} not shown.)")
        }
        return ToolResult(text, open.size, ACCOUNT)
    }

    private fun describe(a: BankAccountRow): String = buildString {
        append(a.account_name ?: typeName(a.account_type).replaceFirstChar { it.uppercase() })
        append(" (").append(typeName(a.account_type)).append(", ").append(a.institution).append("): ")
        val owed = a.account_type in DEBT
        when {
            owed && a.balance < 0 -> append("you owe ").append(money(-a.balance, a.currency_code))
            owed && a.balance > 0 -> append(money(a.balance, a.currency_code)).append(" credit")
            owed -> append("nothing owed")
            else -> append(money(a.balance, a.currency_code))
        }
        if (a.account_use == BankAccountUse.BUSINESS) append(" · business").append(a.business_name?.let { " ($it)" } ?: "")
    }

    private companion object {
        val CASH = setOf(BankAccountType.CHECKING, BankAccountType.SAVINGS)
        val DEBT = setOf(BankAccountType.CREDIT_CARD, BankAccountType.LOAN)
    }
}

/** What was spent in a time range (default: the last 30 days), with the biggest merchants. */
class SpendingTool @Inject constructor(private val vault: BankingVault, private val clock: Clock) : AgentTool {
    override suspend fun invoke(call: ToolCall): ToolResult {
        val times = TimeRanges(clock)
        val range = times.forSlot(call.args[Slot.TIME_RANGE.key]) ?: times.lastDays(30)
        val asked = call.askedWhose()
        val whose = asked ?: Whose.PERSONAL
        val (spending, other) = call.reads(vault).transactions(range.fromDate, range.toDate).filter(::isSpending)
            .partition { whose.includes(it.purpose) }
        // Personal by default: say what was left out, so business spending is never silently missing.
        val leftOut = if (asked == null && other.isNotEmpty()) other.sumOf { -it.amount } else null
        if (spending.isEmpty()) {
            val text = "I found no ${asked?.adjective.orEmpty()}spending ${range.label} in your vault." +
                (leftOut?.let { " Business spending was ${money(it)}; ask about business spending to see it." } ?: "")
            return ToolResult(text, 0, TRANSACTION)
        }

        val byMerchant = spending.groupBy(::merchant)
            .map { (name, rows) -> Triple(name, rows.sumOf { -it.amount }, rows.size) }
            .sortedByDescending { it.second }
        val text = buildString {
            append(whose.spentOpening).append(money(spending.sumOf { -it.amount })).append(" ").append(range.label)
            append(" across ").append(plural(spending.size, "charge")).append(".")
            append(if (byMerchant.size > TOP) " Top $TOP:" else "")
            byMerchant.take(TOP).forEach { (name, total, count) ->
                append("\n• ").append(name).append(": ").append(money(total))
                if (count > 1) append(" (").append(plural(count, "charge")).append(")")
            }
            leftOut?.let { append("\n(Business spending of ").append(money(it)).append(" isn't included; ask about business spending to see it.)") }
        }
        return ToolResult(text, spending.size, TRANSACTION)
    }

    private companion object {
        const val TOP = 5
    }
}

/**
 * Recurring monthly charges found in the last [LOOKBACK_DAYS] days: the same merchant charged at
 * least twice, 26 to 35 days apart each time, for amounts within 10% of each other, and charged
 * within the last [STALE_DAYS] days (older ones look cancelled).
 */
class SubscriptionsTool @Inject constructor(private val vault: BankingVault, private val clock: Clock) : AgentTool {
    override suspend fun invoke(call: ToolCall): ToolResult {
        val today = LocalDate.now(clock)
        val range = TimeRanges(clock).lastDays(LOOKBACK_DAYS)
        val whose = call.whose(Whose.ALL)
        val charges = call.reads(vault).transactions(range.fromDate, range.toDate).filter { isSpending(it) && whose.includes(it.purpose) }
        val recurring = charges.groupBy(::merchant)
            .mapNotNull { (name, rows) -> recurringOrNull(name, rows, today) }
            .sortedByDescending { it.monthly }
        if (recurring.isEmpty()) return ToolResult("I found no recurring monthly ${whose.adjective}charges in your vault.", 0, SUBSCRIPTION)

        val text = buildString {
            append("You have ").append(plural(recurring.size, "recurring charge"))
            append(", about ").append(money(recurring.sumOf { it.monthly })).append(" a month:")
            recurring.forEach { r ->
                append("\n• ").append(r.name).append(": ").append(money(r.monthly)).append(" a month, last charged ")
                append(DAY.format(r.last))
                if (r.business && whose == Whose.ALL) append(" (business)")
            }
        }
        return ToolResult(text, recurring.size, SUBSCRIPTION)
    }

    private data class Recurring(val name: String, val monthly: Double, val last: LocalDate, val business: Boolean)

    private fun recurringOrNull(name: String, rows: List<BankTransactionRow>, today: LocalDate): Recurring? {
        if (rows.size < 2) return null
        val sorted = rows.sortedBy { it.transaction_date }
        val dates = sorted.map { LocalDate.parse(it.transaction_date.take(10)) }
        val monthlyGaps = dates.zipWithNext().all { (a, b) -> ChronoUnit.DAYS.between(a, b) in 26..35 }
        val amounts = sorted.map { -it.amount }
        val steady = amounts.max() <= amounts.min() * 1.1
        val recent = ChronoUnit.DAYS.between(dates.last(), today) <= STALE_DAYS
        return if (monthlyGaps && steady && recent) Recurring(name, amounts.last(), dates.last(), sorted.last().purpose == BankAccountUse.BUSINESS) else null
    }

    private companion object {
        const val LOOKBACK_DAYS = 100L
        const val STALE_DAYS = 40L
    }
}

/** Charges (money spent; not transfers or card payments) in a time range (default: the last 30 days), newest first. */
class ChargesTool @Inject constructor(private val vault: BankingVault, private val clock: Clock) : AgentTool {
    override suspend fun invoke(call: ToolCall): ToolResult {
        val times = TimeRanges(clock)
        val range = times.forSlot(call.args[Slot.TIME_RANGE.key]) ?: times.lastDays(30)
        val whose = call.whose(Whose.ALL)
        val charges = call.reads(vault).transactions(range.fromDate, range.toDate).filter { isSpending(it) && whose.includes(it.purpose) }
        if (charges.isEmpty()) return ToolResult("I found no ${whose.adjective}charges ${range.label} in your vault.", 0, TRANSACTION)

        val text = buildString {
            append("Your ").append(plural(charges.size, "charge")).append(" ").append(range.label)
            append(if (charges.size > SHOWN) ", newest first (the latest $SHOWN):" else ", newest first:")
            charges.take(SHOWN).forEach { t ->
                append("\n• ").append(DAY.format(LocalDate.parse(t.transaction_date.take(10)))).append(": ")
                append(merchant(t)).append(", ").append(money(-t.amount))
                if (t.transaction_type != BankTransactionType.DEBIT) append(" (").append(t.transaction_type.name.lowercase()).append(")")
                t.account_name?.let { append(" on ").append(it) }
                if (t.purpose == BankAccountUse.BUSINESS && whose == Whose.ALL) append(" · business")
            }
            append("\nIf you don't recognize one, ask me to dispute it.")
        }
        return ToolResult(text, charges.size, TRANSACTION)
    }

    private companion object {
        const val SHOWN = 10
    }
}

// ---- Whose money ----

/** The purpose slot: business, personal or all (both). */
private enum class Whose(val adjective: String, val spentOpening: String) {
    PERSONAL("personal ", "You spent "),
    BUSINESS("business ", "Business spending was "),
    ALL("", "You spent (personal and business) "),
    ;

    fun includes(use: BankAccountUse): Boolean = this == ALL || name == use.name
}

/** What the user asked for; null when they didn't say. */
private fun ToolCall.askedWhose(): Whose? = when (args[Slot.PURPOSE.key]) {
    "business" -> Whose.BUSINESS
    "personal" -> Whose.PERSONAL
    "all" -> Whose.ALL
    else -> null
}

private fun ToolCall.whose(default: Whose): Whose = askedWhose() ?: default

private const val BUSINESS_HINT = " To mark one, open it in Banking and turn on Business account."

// ---- Shared formatting ----

private const val ACCOUNT = "account"
private const val TRANSACTION = "transaction"
private const val SUBSCRIPTION = "subscription"
private const val USD = "USD"
private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)

private val TimeRange.fromDate: String get() = start.toLocalDate().toString()
private val TimeRange.toDate: String get() = end.toLocalDate().toString()

/** Money spent: out of an account, not moved between the user's own accounts or paying off a card. */
private fun isSpending(t: BankTransactionRow): Boolean =
    t.amount < 0 && t.transaction_type != BankTransactionType.TRANSFER && t.transaction_type != BankTransactionType.PAYMENT &&
        // Rows saved before their card-payment wording was known are still typed DEBIT.
        !BankTransactionRules.isCardPayment(t.description)

private fun merchant(t: BankTransactionRow): String = t.merchant_name?.takeIf { it.isNotBlank() } ?: t.description

private fun typeName(type: BankAccountType): String = type.name.lowercase().replace('_', ' ')

private fun plural(n: Int, noun: String) = if (n == 1) "1 $noun" else "$n ${noun}s"

/** "$1,234.56" (or the account's own currency). */
private fun money(amount: Double, currency: String = USD): String {
    val format = NumberFormat.getCurrencyInstance(Locale.US)
    runCatching { format.currency = Currency.getInstance(currency) }
    return format.format(abs(amount))
}
