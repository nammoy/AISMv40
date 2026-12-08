package com.app.aisheildme.namtran.tier1_ui.feature.bankimport

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.app.aisheildme.namtran.tier1_ui.designsystem.AppColors
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SimpleAppBar
import com.app.aisheildme.namtran.tier1_ui.feature.bankimport.BankImportViewModel.Step
import com.app.aisheildme.namtran.tier2_vault.bankimport.ImportedBankAccount
import com.app.aisheildme.namtran.tier2_vault.bankimport.TransactionKey
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** Banking → Import bank file. Opened after the vault is unlocked. */
@Composable
fun BankImportScreen(
    onBack: () -> Unit,
    onAskAgent: () -> Unit,
    viewModel: BankImportViewModel = hiltViewModel(),
) {
    val step by viewModel.step.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { viewModel.onFileChosen(it) }
    // Banks label these files inconsistently, so any file can be picked; the reader checks the content.
    val choose = {
        picker.launch(
            arrayOf(
                "application/x-ofx", "application/vnd.intu.qfx", "application/x-qfx", "text/csv", "text/comma-separated-values",
                "application/csv", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "application/octet-stream", "text/plain", "*/*",
            ),
        )
    }

    Scaffold(
        topBar = { SimpleAppBar(title = "Import bank file", onBack = onBack) },
        containerColor = AppColors.LightBackground,
        bottomBar = {
            (step as? Step.Columns)?.let { c ->
                Box(Modifier.fillMaxWidth().background(AppColors.LightBackground).navigationBarsPadding().padding(16.dp)) {
                    Button(onClick = viewModel::confirmColumns, enabled = c.ready, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            when {
                                !c.layout.isComplete -> "Pick the amount column"
                                c.reading.transactions.isEmpty() -> "No rows can be read with these columns"
                                !c.descriptionIsText -> "The Description column holds numbers, not text"
                                c.target == null -> "Pick the account"
                                c.target == BankImportViewModel.Target.New && !c.newLast4Valid -> "Enter the account's last 4"
                                c.target == BankImportViewModel.Target.New && c.newBank.isBlank() -> "Enter the bank's name"
                                !c.balanceValid -> "Check the balance"
                                else -> "Continue"
                            },
                        )
                    }
                }
            }
            (step as? Step.Review)?.let { review ->
                Box(Modifier.fillMaxWidth().background(AppColors.LightBackground).navigationBarsPadding().padding(16.dp)) {
                    val ready = review.keep.isNotEmpty() && review.bankName.isNotBlank()
                    Button(onClick = viewModel::save, enabled = ready, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            when {
                                review.keep.isEmpty() -> "Select accounts to save"
                                review.bankName.isBlank() -> "Enter the bank's name"
                                review.keep.size == 1 -> "Save 1 account to my vault"
                                else -> "Save ${review.keep.size} accounts to my vault"
                            },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val s = step) {
                Step.Choose -> ChooseFile(onChoose = choose)
                is Step.Reading -> Busy(s.message)
                Step.Saving -> Busy("Saving to your encrypted vault…")
                is Step.Columns -> CsvColumns(
                    s,
                    onLayout = viewModel::onLayoutChange,
                    onTarget = viewModel::onTargetChange,
                    onNewType = viewModel::onNewTypeChange,
                    onNewLast4 = viewModel::onNewLast4Change,
                    onNewBank = viewModel::onNewBankChange,
                    onBalance = viewModel::onBalanceChange,
                )
                is Step.Review -> Review(
                    s,
                    onToggle = viewModel::toggle,
                    onToggleDuplicate = viewModel::toggleDuplicate,
                    onBankName = viewModel::onBankNameChange,
                    onChangeColumns = viewModel::backToColumns,
                    onBusiness = viewModel::setBusiness,
                )
                is Step.Done -> Done(s, onAskAgent = onAskAgent, onAnother = viewModel::startOver, onClose = onBack)
                is Step.Problem -> Problem(s.message, onChoose = { viewModel.startOver(); choose() })
            }
        }
    }
}

@Composable
private fun ChooseFile(onChoose: () -> Unit) {
    // Scrolls: with large text the instructions can push the button below the screen.
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Bring your accounts and transactions from your bank into your vault.", style = MaterialTheme.typography.titleMedium, color = AppColors.BrandText)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "1. On your bank's website, open an account and look for \"Download account activity\" (or \"Export\").",
                "2. Pick a date range and the format Quicken (.qfx), Money / OFX (.ofx) or QuickBooks (.qbo). If your bank only offers CSV (Excel), that works too.",
                "3. Tap Choose file and pick the downloaded file. Repeat for each account; overlapping dates are fine.",
                "4. Check the accounts, then Save. Ask AI-ShieldMe can then answer about balances and spending.",
            ).forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText) }
        }
        PrivacyNote("You never give the app your bank password. The file is read on this phone, nothing is uploaded, and only the last 4 digits of account numbers are kept.")
        Text("Works with files from most banks and brokerages: checking, savings, credit cards and investment accounts (cash and total value).", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        Text(
            "QuickBooks Online: on the bank transactions (Banking) page, pick the account and export its transactions; pick that file here. QuickBooks' payee, category and Business / Personal come along.",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray,
        )
        Spacer(Modifier.height(8.dp))
        Button(onClick = onChoose, modifier = Modifier.fillMaxWidth()) { Text("Choose file") }
    }
}

@Composable
private fun PrivacyNote(text: String) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppColors.LightSurface).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Default.Lock, contentDescription = null, tint = AppColors.BrandBlue, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = AppColors.BrandText)
    }
}

@Composable
private fun Busy(text: String) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Spacer(Modifier.height(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
    }
}

@Composable
private fun Review(
    review: Step.Review,
    onToggle: (String) -> Unit,
    onToggleDuplicate: (TransactionKey) -> Unit,
    onBankName: (String) -> Unit,
    onChangeColumns: () -> Unit,
    onBusiness: (accountKey: String, businessName: String?) -> Unit,
) {
    val d = review.draft
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppColors.LightSurface).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("From \"${review.fileName}\" (${d.format}).", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                if (review.columns != null) {
                    TextButton(onClick = onChangeColumns, contentPadding = PaddingValues(0.dp)) { Text("Change columns or account") }
                }
                OutlinedTextField(
                    value = review.bankName,
                    onValueChange = onBankName,
                    label = { Text("Bank") },
                    placeholder = { Text("For example Chase") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (d.skipped.isNotEmpty()) {
                    Text(
                        "Not imported in this version: " + d.skipped.entries.joinToString { "${it.value} ${it.key}" },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray,
                    )
                }
            }
        }
        item {
            Text("Accounts (${d.accounts.size})", style = MaterialTheme.typography.titleSmall, color = AppColors.BrandText, modifier = Modifier.padding(top = 8.dp))
        }
        items(d.accounts, key = { it.key }) { account ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AppColors.LightSurface)
                    .clickable { onToggle(account.key) }.padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = account.key in review.keep, onCheckedChange = { onToggle(account.key) })
                Column(Modifier.weight(1f).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(account.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = AppColors.BrandText)
                    Text(summary(account), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    balanceLine(account)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AppColors.BrandText) }
                    if (account.key in review.keep) {
                        BusinessChoice(
                            businessName = review.business[account.key],
                            onChange = { onBusiness(account.key, it) },
                        )
                    }
                }
            }
        }
        val duplicates = review.shownDuplicates
        if (duplicates.isNotEmpty()) {
            item {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Possible duplicates (${duplicates.size})", style = MaterialTheme.typography.titleSmall, color = AppColors.BrandText)
                    Text(
                        "These look like transactions already in your vault. Left unticked, they aren't saved again; the vault's copy gets any details this file adds (posted date, category, type). Tick one only if it's really a separate transaction.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray,
                    )
                }
            }
            items(duplicates, key = { "dup:${it.key.accountKey}:${it.key.externalId}" }) { dup ->
                val currency = d.accounts.firstOrNull { it.key == dup.key.accountKey }?.currency ?: "USD"
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AppColors.LightSurface)
                        .clickable { onToggleDuplicate(dup.key) }.padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = dup.key in review.confirmed, onCheckedChange = { onToggleDuplicate(dup.key) })
                    Column(Modifier.weight(1f).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "${dup.incoming.date} · ${dup.incoming.description} · ${money(dup.incoming.amount, currency)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppColors.BrandText,
                        )
                        Text(
                            "Already in vault: ${dup.existingDate} · ${dup.existingDescription}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray,
                        )
                    }
                }
            }
        }
    }
}

/**
 * "Business account", with the business's name once ticked. Unticked leaves an account already in the
 * vault as it is; its own screen changes it.
 */
@Composable
private fun BusinessChoice(businessName: String?, onChange: (String?) -> Unit) {
    val ticked = businessName != null
    Row(
        Modifier.fillMaxWidth().clickable { onChange(if (ticked) null else "") },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = ticked, onCheckedChange = { onChange(if (it) "" else null) })
        Text("Business account", style = MaterialTheme.typography.bodySmall, color = AppColors.BrandText)
    }
    if (ticked) {
        OutlinedTextField(
            value = businessName.orEmpty(),
            onValueChange = { onChange(it.take(80)) },
            label = { Text("Business name (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun money(amount: Double, currency: String): String {
    val format = NumberFormat.getCurrencyInstance(Locale.US)
    runCatching { format.currency = Currency.getInstance(currency) }
    return format.format(amount)
}

private fun summary(a: ImportedBankAccount): String {
    val n = a.transactions.size
    val count = if (n == 1) "1 transaction" else "$n transactions"
    val from = a.startDate ?: a.transactions.minOfOrNull { it.date }
    val to = a.endDate ?: a.transactions.maxOfOrNull { it.date }
    return if (from != null && to != null) "$count, $from to $to" else count
}

private fun balanceLine(a: ImportedBankAccount): String? {
    val balance = a.balance ?: return null
    val format = NumberFormat.getCurrencyInstance(Locale.US)
    runCatching { format.currency = Currency.getInstance(a.currency) }
    val asOf = a.balanceAsOf?.let { " on $it" } ?: ""
    return when {
        a.type == BankAccountType.CREDIT_CARD && balance < 0 -> "You owe ${format.format(-balance)}$asOf"
        a.type == BankAccountType.INVESTMENT -> "Value ${format.format(balance)}$asOf"
        else -> "Balance ${format.format(balance)}$asOf"
    }
}

@Composable
private fun Done(done: Step.Done, onAskAgent: () -> Unit, onAnother: () -> Unit, onClose: () -> Unit) {
    val r = done.result
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(24.dp))
        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = AppColors.Success, modifier = Modifier.size(56.dp))
        Text(if (r.transactions > 0 || r.accountsAdded > 0 || r.detailsAdded > 0) "Saved to your vault" else "Nothing new to save", style = MaterialTheme.typography.titleMedium, color = AppColors.BrandText)
        Text("${done.bankName}: " + r.toString().replaceFirstChar { it.uppercase() } + ".", style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText)
        if (r.alreadyInVault > 0) {
            Text("${r.alreadyInVault} were already in your vault and weren't added again.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
        if (r.detailsAdded > 0) {
            val n = r.detailsAdded
            Text("Updated ${if (n == 1) "1 transaction" else "$n transactions"} already in your vault (description, posted date, category or type).", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
        if (r.skippedAsDuplicates > 0) {
            val n = r.skippedAsDuplicates
            Text("${if (n == 1) "1 possible duplicate was" else "$n possible duplicates were"} left out.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
        if (r.balancesMatched > 0) {
            Text("Balances now match the bank's figures in the file.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = onAskAgent, modifier = Modifier.fillMaxWidth()) { Text("Ask AI-ShieldMe about them") }
        OutlinedButton(onClick = onAnother, modifier = Modifier.fillMaxWidth()) { Text("Import another file") }
        TextButton(onClick = onClose) { Text("Done") }
    }
}

@Composable
private fun Problem(message: String, onChoose: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("That file couldn't be imported", style = MaterialTheme.typography.titleMedium, color = AppColors.BrandText)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = AppColors.Error)
        Button(onClick = onChoose, modifier = Modifier.fillMaxWidth()) { Text("Choose another file") }
    }
}
