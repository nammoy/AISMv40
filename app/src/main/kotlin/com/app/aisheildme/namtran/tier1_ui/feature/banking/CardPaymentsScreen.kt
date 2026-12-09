package com.app.aisheildme.namtran.tier1_ui.feature.banking

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.app.aisheildme.namtran.tier1_ui.designsystem.AppColors
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.EmptyState
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.FullScreenLoader
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SimpleAppBar
import com.app.aisheildme.namtran.tier2_vault.bankimport.CardPayments
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CommerceDao
import com.app.aisheildme.namtran.tier2_vault.data.repository.VaultUserRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

/**
 * Banking → Card payments: each payment from a bank account to a credit card with the card's side of
 * it, and, for a card whose statement closing day the user gave, each statement's purchases against
 * what was paid for it ([CardPayments]).
 */
@HiltViewModel
class CardPaymentsViewModel @Inject constructor(
    private val commerce: CommerceDao,
    private val users: VaultUserRepository,
) : ViewModel() {

    private val _report = MutableStateFlow<VaultList<CardPayments.Report>>(VaultList.Loading)
    val report: StateFlow<VaultList<CardPayments.Report>> = _report.asStateFlow()

    init {
        reload()
    }

    private fun reload() {
        viewModelScope.launch {
            _report.value = try {
                val userId = users.currentUserId() ?: throw IllegalStateException("Please sign in first.")
                val cards = commerce.bankAccounts(userId).filter { it.account_type == BankAccountType.CREDIT_CARD }.map {
                    CardPayments.Card(it.bank_account_id, it.account_name?.takeIf { n -> n.isNotBlank() } ?: "${it.institution} card", it.statement_closing_day)
                }
                VaultList.Ready(listOf(CardPayments.check(cards, commerce.bankTransactions(userId, "0000-01-01", "9999-12-31"))))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                VaultList.Problem(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Saves a card's closing day; false when it isn't 1-31 (blank clears it). */
    fun setClosingDay(accountId: Long, text: String): Boolean {
        val day = text.trim().ifEmpty { null }?.toIntOrNull()
        if (text.isNotBlank() && (day == null || day !in 1..31)) return false
        viewModelScope.launch {
            runCatching {
                val userId = users.currentUserId() ?: return@launch
                commerce.setStatementClosingDay(userId, accountId, day)
                reload()
            }
        }
        return true
    }
}

@Composable
fun CardPaymentsScreen(
    onBack: () -> Unit,
    viewModel: CardPaymentsViewModel = hiltViewModel(),
) {
    val report by viewModel.report.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<CardPayments.Card?>(null) }

    editing?.let { card ->
        ClosingDayDialog(card, onSave = { text -> if (viewModel.setClosingDay(card.accountId, text)) editing = null }, onDismiss = { editing = null })
    }

    Scaffold(
        topBar = { SimpleAppBar(title = "Card payments", onBack = onBack) },
        containerColor = AppColors.LightBackground,
    ) { padding ->
        when (val s = report) {
            VaultList.Loading -> FullScreenLoader(Modifier.padding(padding))
            is VaultList.Problem -> EmptyState(text = s.message, modifier = Modifier.padding(padding))
            is VaultList.Ready -> {
                val r = s.items.single()
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item { Hint("Payments from your bank accounts to credit cards, matched with the card's side of each one.") }
                    if (r.cards.isEmpty()) {
                        item { EmptyState(text = "No credit card yet. Import your card's download to check its payments.") }
                    }
                    if (r.cards.isNotEmpty()) {
                        item { Heading("Statements") }
                        items(r.cards, key = { "card-${it.accountId}" }) { card ->
                            Row(
                                Modifier.fillMaxWidth().clickable { editing = card }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(card.name, style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText)
                                    Text(
                                        card.closingDay?.let { "Statement closes on day $it of the month · tap to change" }
                                            ?: "Tap to give its statement closing day (on the statement) to check each statement",
                                        style = MaterialTheme.typography.bodySmall, color = AppColors.BrandBlue,
                                    )
                                }
                            }
                        }
                        items(r.statements, key = { "statement-${it.cardAccountId}-${it.closing}" }) { st -> StatementLine(st) }
                    }
                    item { Heading("Payments") }
                    if (r.transfers.isEmpty()) {
                        item { Hint("No card payments found in your imported accounts.") }
                    }
                    items(r.transfers, key = { "transfer-${it.date}-${it.amount}-${it.cardDate}-${it.bankAccount}" }) { t -> TransferLine(t) }
                }
            }
        }
    }
}

@Composable
private fun StatementLine(st: CardPayments.Statement) {
    val (verdict, color) = when (st.status) {
        CardPayments.Status.MATCHES -> "Matches: paid in full" to Color(0xFF2E7D32)
        CardPayments.Status.DIFFERS -> {
            val d = st.difference
            (if (d > 0) "Paid ${money(d)} more" else "Paid ${money(-d)} less") +
                " than the new purchases (an earlier balance, interest or fees, or a partial or extra payment)" to Color(0xFFB26A00)
        }
        CardPayments.Status.PARTLY_IMPORTED ->
            "Can't check: the card's transactions start ${day(st.importedFrom.orEmpty())}, after this cycle began" to AppColors.TextHint
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            "${st.card}: statement closing ${day(st.closing)}",
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = AppColors.BrandText,
        )
        Text(
            "Purchases less returns ${day(st.cycleStart)} – ${day(st.closing)}: ${money(st.charges)} · Paid ${money(st.paid)}" +
                st.payments.joinToString("") { p -> "\n• ${money(p.amount)} on ${day(p.cardDate ?: p.date)}" + (p.bankAccount?.let { " from $it" } ?: "") },
            style = MaterialTheme.typography.bodySmall, color = AppColors.TextHint,
        )
        Text(verdict, style = MaterialTheme.typography.bodySmall, color = color)
    }
    HorizontalDivider(color = AppColors.LightBackground)
}

@Composable
private fun TransferLine(t: CardPayments.Transfer) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                "${day(t.date)} · ${t.bankAccount ?: "An account not imported"} → ${t.card ?: "a card not imported"}",
                style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText,
            )
            Text(
                when {
                    t.card != null && t.bankAccount != null -> "Arrived on the card ${day(t.cardDate!!)}"
                    t.card == null -> "No card in AI-ShieldMe shows this payment. Import that card's download to match it."
                    else -> "Paid from an account that isn't imported."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (t.card != null && t.bankAccount != null) AppColors.TextHint else Color(0xFFB26A00),
            )
        }
        Text(money(t.amount), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = AppColors.BrandText)
    }
    HorizontalDivider(color = AppColors.LightBackground)
}

@Composable
private fun ClosingDayDialog(card: CardPayments.Card, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(card.closingDay?.toString().orEmpty()) }
    var error by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Statement closing day", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "The day of the month ${card.name}'s statement closes. It's on the statement (\"Opening/Closing Date\"). Leave it blank to stop checking statements.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter(Char::isDigit).take(2); error = false },
                    label = { Text("Day (1-31)") },
                    singleLine = true,
                    isError = error,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                if (error) Text("Type a day from 1 to 31.", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB00020))
            }
        },
        confirmButton = { TextButton(onClick = { error = text.isNotBlank() && text.toIntOrNull() !in 1..31; if (!error) onSave(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = AppColors.TextHint) } },
    )
}

@Composable
private fun Heading(text: String) =
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = AppColors.BrandText, modifier = Modifier.padding(top = 12.dp))

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = AppColors.TextHint)

private val DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US)
private fun day(iso: String): String = runCatching { LocalDate.parse(iso).format(DAY) }.getOrDefault(iso)
