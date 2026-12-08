package com.app.aisheildme.namtran.tier1_ui.feature.banking

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.app.aisheildme.namtran.tier1_ui.designsystem.AppColors
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.ConfirmDialog
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.EmptyState
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.FullScreenLoader
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.RecordRow
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SettingsRow
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SimpleAppBar
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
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
                                subtitle = account.institution +
                                    (if (account.account_use == BankAccountUse.BUSINESS) " · business" + (account.business_name?.let { " ($it)" } ?: "") else "") +
                                    if (account.closed_date != null) " · closed" else "",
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
    val removal by viewModel.removal.collectAsStateWithLifecycle()
    val account by viewModel.account.collectAsStateWithLifecycle()
    val deleted by viewModel.deleted.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { viewModel.onRemoveFileChosen(it) }

    RemovalDialog(removal, onConfirm = viewModel::confirmRemoval, onDismiss = viewModel::dismissRemoval)
    val purposeEdit by viewModel.purposeEdit.collectAsStateWithLifecycle()
    purposeEdit?.let { PurposeDialog(it, onSet = viewModel::setPurpose, onDismiss = viewModel::dismissPurpose) }
    // Gone from the vault: back to the accounts list.
    LaunchedEffect(deleted) { if (deleted) onBack() }
    if (confirmDelete) {
        val count = (transactions as? VaultList.Ready)?.items?.size ?: 0
        val shown = if (count == BankAccountViewModel.LIMIT) "all its transactions" else if (count == 1) "its 1 transaction" else "its $count transactions"
        ConfirmDialog(
            title = "Delete this account?",
            message = "\"${viewModel.route.title}\" and $shown will be removed from your vault. This can't be undone; " +
                "importing the bank's file again brings them back. Your other accounts aren't touched.",
            confirmText = "Delete",
            onConfirm = { confirmDelete = false; viewModel.deleteAccount() },
            onDismiss = { confirmDelete = false },
        )
    }

    Scaffold(
        topBar = { SimpleAppBar(title = viewModel.route.title, onBack = onBack) },
        containerColor = AppColors.LightBackground,
    ) { padding ->
        when (val s = transactions) {
            VaultList.Loading -> FullScreenLoader(Modifier.padding(padding))
            is VaultList.Problem -> EmptyState(text = s.message, modifier = Modifier.padding(padding))
            is VaultList.Ready -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                ) {
                    if (s.items.isNotEmpty()) {
                        item {
                            SettingsRow(
                                title = if (removal == FileRemoval.Reading) "Reading the file…" else "Remove a file's transactions",
                                subtitle = "Imported a file into the wrong account? Pick the same file to take its transactions out",
                                onClick = { if (removal != FileRemoval.Reading) picker.launch(arrayOf("*/*")) },
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                    }
                    account?.let { a ->
                        item { AccountUseRows(a, onSet = viewModel::setUse) }
                    }
                    item {
                        SettingsRow(
                            title = "Delete account",
                            subtitle = "Removes this account and all its transactions from your vault",
                            onClick = { confirmDelete = true },
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    if (s.items.isEmpty()) {
                        item { EmptyState(text = "No transactions in this account.") }
                    }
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
                    if (s.items.isNotEmpty()) {
                        item {
                            Text(
                                "Tap a transaction to mark it personal or business.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.TextHint,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                    }
                    items(s.items, key = { it.banking_transaction_id }) { t ->
                        TransactionLine(t, onClick = { viewModel.onTransactionTapped(t) })
                        HorizontalDivider(color = AppColors.LightBackground)
                    }
                }
            }
        }
    }
}

/** "Business account" switch, and the business's name once it is one. */
@Composable
private fun AccountUseRows(a: BankAccountRow, onSet: (BankAccountUse, String?) -> Unit) {
    val business = a.account_use == BankAccountUse.BUSINESS
    var editing by remember { mutableStateOf(false) }
    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsRow(
            title = "Business account",
            subtitle = if (business) {
                "Left out of your personal spending; ask about \"business spending\" to see it"
            } else {
                "Turn on if this account is for a business, so its spending isn't counted as yours"
            },
            onClick = { onSet(if (business) BankAccountUse.PERSONAL else BankAccountUse.BUSINESS, a.business_name) },
            trailing = {
                Switch(
                    checked = business,
                    onCheckedChange = { onSet(if (it) BankAccountUse.BUSINESS else BankAccountUse.PERSONAL, a.business_name) },
                )
            },
        )
        if (business) {
            SettingsRow(
                title = "Business name",
                subtitle = a.business_name ?: "Not given (optional)",
                onClick = { editing = true },
            )
        }
    }
    if (editing) {
        var text by remember { mutableStateOf(a.business_name.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Business name", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(80) },
                    placeholder = { Text("For example Tran Consulting LLC") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = { onSet(BankAccountUse.BUSINESS, text); editing = false }) { Text("Save", color = AppColors.BrandBlue) }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel", color = AppColors.TextHint) } },
            containerColor = AppColors.LightSurface,
        )
    }
}

@Composable
private fun RemovalDialog(state: FileRemoval, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    when (state) {
        is FileRemoval.Confirm -> {
            val r = state.removal
            val count = "${r.found} transaction${if (r.found == 1) "" else "s"}"
            val notHere = if (r.found < r.inFile) " ${r.inFile - r.found} of the file's ${r.inFile} aren't in this account." else ""
            val balance = if (r.balanceKept) {
                "The balance stays as it is. If that import changed it, import this account's newest file again to reset it."
            } else {
                "The balance changes by ${money(-r.amount, signed = true)}."
            }
            ConfirmDialog(
                title = "Remove $count?",
                message = "$count from \"${state.fileName}\", ${money(r.amount, signed = true)} in all, will be removed " +
                    "from this account.$notHere Other accounts aren't touched. $balance",
                confirmText = "Remove",
                onConfirm = onConfirm,
                onDismiss = onDismiss,
            )
        }
        is FileRemoval.Message -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(state.title, fontWeight = FontWeight.Bold) },
            text = { Text(state.text) },
            confirmButton = { TextButton(onClick = onDismiss) { Text("OK", color = AppColors.BrandBlue) } },
            containerColor = AppColors.LightSurface,
        )
        FileRemoval.Idle, FileRemoval.Reading -> Unit
    }
}

/**
 * Personal or business for one transaction, and optionally every other one from the same payee
 * (e.g. all "Online Payment … To HL" rows). The user's choice wins over the account's label and the file's.
 */
@Composable
private fun PurposeDialog(edit: PurposeEdit, onSet: (BankAccountUse, Boolean) -> Unit, onDismiss: () -> Unit) {
    val t = edit.transaction
    val business = t.purpose == BankAccountUse.BUSINESS
    var samePayee by remember(edit) { mutableStateOf(edit.others > 0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (business) "Make this personal?" else "Make this business?", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${t.payee}\n${t.transaction_date} · ${money(t.amount, signed = true)} · now ${if (business) "business" else "personal"}")
                Text(
                    if (business) "Personal transactions are counted in your spending; business ones only when you ask about business spending."
                    else "Business transactions are left out of your personal spending.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.TextHint,
                )
                if (edit.others > 0) {
                    Row(
                        Modifier.fillMaxWidth().clickable { samePayee = !samePayee },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = samePayee, onCheckedChange = { samePayee = it })
                        Text("Also the ${if (edit.others == 1) "other transaction" else "${edit.others} other transactions"} from this payee")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSet(if (business) BankAccountUse.PERSONAL else BankAccountUse.BUSINESS, samePayee) }) {
                Text(if (business) "Make personal" else "Make business", color = AppColors.BrandBlue)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = AppColors.TextHint) } },
        containerColor = AppColors.LightSurface,
    )
}

@Composable
private fun TransactionLine(t: BankTransactionRow, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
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
    if (t.purpose == BankAccountUse.BUSINESS) append(" · business")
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
