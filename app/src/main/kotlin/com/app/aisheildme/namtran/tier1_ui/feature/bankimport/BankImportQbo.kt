@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.app.aisheildme.namtran.tier1_ui.feature.bankimport

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.app.aisheildme.namtran.tier1_ui.designsystem.AppColors
import com.app.aisheildme.namtran.tier1_ui.feature.bankimport.BankImportViewModel.Step
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboReportKind
import java.text.NumberFormat
import java.util.Locale

/** Import bank file → a QuickBooks Online report: which company, and what saving adds. */
@Composable
internal fun QboReview(r: Step.QboReview, onCompanyName: (String) -> Unit) {
    val d = r.draft
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        QCard {
            Text("\"${r.fileName}\"", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            Text(
                "QuickBooks Online: ${d.reportTitle ?: d.kind.title}" + (d.period?.let { ", $it" } ?: ""),
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = AppColors.BrandText,
            )
            Text(
                "Saved apart from your bank transactions, so spending isn't counted twice when QuickBooks pulls the same bank.",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray,
            )
        }

        QSection("Company")
        QCard {
            OutlinedTextField(
                value = r.companyName, onValueChange = onCompanyName, label = { Text("QuickBooks company") },
                placeholder = { Text("As named in QuickBooks") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            if (r.companies.isNotEmpty()) {
                Text("Already in your vault:", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    r.companies.forEach { c -> AssistChip(onClick = { onCompanyName(c) }, label = { Text(c) }) }
                }
            }
        }

        QSection("What this file adds")
        QCard {
            val p = r.preview
            if (p == null) {
                Text(
                    if (r.companyName.isBlank()) "Enter the company name to see what's new." else "Checking your vault…",
                    style = MaterialTheme.typography.bodyMedium, color = Color.Gray,
                )
            } else {
                val lines = listOfNotNull(
                    if (!p.companyKnown) "A new company in your vault" else null,
                    countLine(p.newTransactions, "new transaction"),
                    countLine(p.newAccounts, "new account"),
                    countLine(p.newVendors, "new vendor"),
                    countLine(p.newCustomers, "new customer"),
                )
                if (lines.isEmpty()) Text("Nothing new: everything in this file is already in your vault.", style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText)
                lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText) }
                if (p.alreadyInVault > 0) {
                    Text("${p.alreadyInVault} transaction(s) are already in your vault and won't be added again.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                }
            }
            if (d.kind == QboReportKind.ACCOUNTS) Text("${d.accounts.size} accounts in the file.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            if (d.skipped.isNotEmpty()) {
                Text("Left out: " + d.skipped.entries.joinToString { "${it.value} ${it.key}" }, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        }

        if (d.transactions.isNotEmpty()) {
            QSection("Latest transactions")
            QCard {
                d.transactions.take(PREVIEW).forEach { t ->
                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(t.date, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                            Text(
                                t.name ?: t.memo ?: t.typeText, style = MaterialTheme.typography.bodySmall, color = AppColors.BrandText,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            )
                            Text(usd(t.total), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = AppColors.BrandText)
                        }
                        val accounts = t.lines.mapNotNull { it.account }.distinct()
                        Text(
                            listOf(t.typeText).plus(accounts).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall, color = Color.Gray, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text("${d.transactions.size} transactions in the file.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        }
    }
}

@Composable
internal fun QboDone(done: Step.QboDone, onAnother: () -> Unit, onClose: () -> Unit) {
    val r = done.result
    val parts = listOfNotNull(
        countLine(r.transactions, "transaction"),
        countLine(r.accountsAdded, "account"),
        countLine(r.vendorsAdded, "vendor"),
        countLine(r.customersAdded, "customer"),
    )
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(24.dp))
        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = AppColors.Success, modifier = Modifier.size(56.dp))
        Text(if (parts.isEmpty() && r.accountsUpdated == 0) "Nothing new to save" else "Saved to your vault", style = MaterialTheme.typography.titleMedium, color = AppColors.BrandText)
        Text(
            "${done.companyName} (QuickBooks): " + (if (parts.isEmpty()) "no new records" else parts.joinToString(", ") + " added") + ".",
            style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText,
        )
        if (r.accountsUpdated > 0) Text("${r.accountsUpdated} account type(s) filled in from the account list.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        if (r.alreadyInVault > 0) Text("${r.alreadyInVault} were already in your vault and weren't added again.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        if (done.kind == QboReportKind.TRANSACTIONS) {
            Text("Tip: import the Account List report too, so each account gets its QuickBooks type.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onAnother, modifier = Modifier.fillMaxWidth()) { Text("Import another file") }
        TextButton(onClick = onClose) { Text("Done") }
    }
}

/** The review's Save button text, or null when it can't be saved yet. */
internal fun qboSaveLabel(r: Step.QboReview): String = when {
    r.companyName.isBlank() -> "Enter the company name"
    r.preview == null -> "Checking…"
    else -> "Save to my vault"
}

private fun countLine(n: Int, noun: String): String? = when (n) {
    0 -> null
    1 -> "1 $noun"
    else -> "$n ${noun}s"
}

private fun usd(v: Double): String = NumberFormat.getCurrencyInstance(Locale.US).format(v)

@Composable
private fun QCard(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppColors.LightSurface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
private fun QSection(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = AppColors.BrandText, modifier = Modifier.padding(top = 6.dp))
}

private const val PREVIEW = 8
