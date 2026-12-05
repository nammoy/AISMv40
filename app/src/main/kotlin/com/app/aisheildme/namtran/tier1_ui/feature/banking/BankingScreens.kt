package com.app.aisheildme.namtran.tier1_ui.feature.banking

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.app.aisheildme.namtran.tier1_ui.designsystem.AppColors
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.EmptyState
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.FullScreenLoader
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.RecordRow
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SettingsRow
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SimpleAppBar
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** Banking: the vault's accounts. Opened after the vault is unlocked. */
@Composable
fun BankingScreen(
    onBack: () -> Unit,
    onOpenAccount: (BankAccountRow) -> Unit,
    onImportFile: () -> Unit,
    viewModel: BankingViewModel = hiltViewModel(),
) {
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    // Read again on every return, e.g. after an import.
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = { SimpleAppBar(title = "Banking", onBack = onBack) },
        containerColor = AppColors.LightBackground,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                SettingsRow(
                    title = "Import bank file",
                    subtitle = "Accounts and transactions from your bank's download (OFX, QFX or QBO)",
                    onClick = onImportFile,
                )
            }
            when (val s = accounts) {
                VaultList.Loading -> item { FullScreenLoader() }
                is VaultList.Problem -> item { EmptyState(text = s.message) }
                is VaultList.Ready -> {
                    if (s.items.isEmpty()) {
                        item { EmptyState(text = "No accounts in your vault yet. Import a file from your bank to add them.") }
                    } else {
                        item {
                            Text(
                                "Accounts (${s.items.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = AppColors.BrandText,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        items(s.items, key = { it.bank_account_id }) { account ->
                            RecordRow(
                                title = account.title,
                                subtitle = account.institution + if (account.closed_date != null) " · closed" else "",
                                trailingText = balanceText(account),
                                fallbackInitial = account.institution.take(1),
                                onClick = { onOpenAccount(account) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Banking → one account's latest transactions, newest first. */
@Composable
fun BankAccountScreen(
    onBack: () -> Unit,
    viewModel: BankAccountViewModel = hiltViewModel(),
) {
    val transactions by viewModel.transactions.collectAsStateWithLifecycle()

    Scaffold(
        topBar = { SimpleAppBar(title = viewModel.route.title, onBack = onBack) },
        containerColor = AppColors.LightBackground,
    ) { padding ->
        when (val s = transactions) {
            VaultList.Loading -> FullScreenLoader(Modifier.padding(padding))
            is VaultList.Problem -> EmptyState(text = s.message, modifier = Modifier.padding(padding))
            is VaultList.Ready -> if (s.items.isEmpty()) {
                EmptyState(text = "No transactions in this account.", modifier = Modifier.padding(padding))
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                ) {
                    if (s.items.size == BankAccountViewModel.LIMIT) {
                        item {
                            Text(
                                "The latest ${BankAccountViewModel.LIMIT} transactions.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.TextHint,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                    }
                    items(s.items, key = { it.banking_transaction_id }) { t ->
                        TransactionLine(t)
                        HorizontalDivider(color = AppColors.LightBackground)
                    }
                }
            }
        }
    }
}

@Composable
private fun TransactionLine(t: BankTransactionRow) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(t.description, style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText)
            Text(
                details(t),
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.TextHint,
            )
        }
        Text(
            money(t.amount, signed = true),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (t.amount > 0) AppColors.Success else AppColors.BrandText,
        )
    }
}

/** "Checking ****6789" as the import names it; the type for accounts without a name. */
private val BankAccountRow.title: String
    get() = account_name ?: account_type.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }

/** What a card owes shows negative ("-$139.90"), as in most finance apps; a short figure keeps "****1234" visible. */
private fun balanceText(a: BankAccountRow): String = money(a.balance, currency = a.currency_code)

/** "2026-11-28 · posted 2026-11-29 · Food & Drink · Sale": the bank's own words when its file gave them. */
private fun details(t: BankTransactionRow): String = buildString {
    append(t.transaction_date)
    t.posted_date?.takeIf { it != t.transaction_date }?.let { append(" · posted ").append(it) }
    t.bank_category?.let { append(" · ").append(it) }
    val bankWord = t.bank_type?.takeIf { it.any(Char::isLowerCase) } // "Sale", "Return"; not OFX codes like "POS"
    append(bankWord?.let { " · $it" } ?: kindLabel(t.transaction_type))
}

private fun kindLabel(type: BankTransactionType): String = when (type) {
    BankTransactionType.TRANSFER -> " · transfer"
    BankTransactionType.FEE -> " · fee"
    BankTransactionType.INTEREST -> " · interest"
    BankTransactionType.PAYMENT -> " · payment"
    else -> ""
}

private fun money(amount: Double, signed: Boolean = false, currency: String = "USD"): String {
    val format = NumberFormat.getCurrencyInstance(Locale.US)
    runCatching { format.currency = Currency.getInstance(currency) }
    val text = format.format(amount)
    return if (signed && amount > 0) "+$text" else text
}
