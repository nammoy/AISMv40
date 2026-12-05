@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.app.aisheildme.namtran.tier1_ui.feature.bankimport

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.app.aisheildme.namtran.tier1_ui.designsystem.AppColors
import com.app.aisheildme.namtran.tier1_ui.feature.bankimport.BankImportViewModel.LayoutSource
import com.app.aisheildme.namtran.tier1_ui.feature.bankimport.BankImportViewModel.Step
import com.app.aisheildme.namtran.tier1_ui.feature.bankimport.BankImportViewModel.Target
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvLayout
import com.app.aisheildme.namtran.tier4_vendor.csv.DateOrder
import java.text.NumberFormat
import java.util.Locale

/** Import bank file → a CSV: which column is which, and which account the file belongs to. */
@Composable
internal fun CsvColumns(
    c: Step.Columns,
    onLayout: (CsvLayout) -> Unit,
    onTarget: (Target) -> Unit,
    onNewType: (BankAccountType) -> Unit,
    onNewLast4: (String) -> Unit,
    onNewBank: (String) -> Unit,
    onBalance: (String) -> Unit,
) {
    val layout = c.layout
    val names = c.file.columnNames
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card {
            Text("\"${c.file.fileName}\" (CSV)", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            Text(
                when (c.source) {
                    LayoutSource.REMEMBERED -> "Columns are set the way you confirmed for this bank before. Check the preview below."
                    LayoutSource.AI -> "On-device AI suggested which column is which, and every row was checked against it. " +
                        "Check the preview below; once saved, it's remembered for next time."
                    LayoutSource.RULES -> "A CSV file is laid out differently by each bank. Check which column is which; it's remembered for next time."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = AppColors.BrandText,
            )
            if (c.source == LayoutSource.AI) {
                Text("Suggested by on-device AI · nothing left this phone", style = MaterialTheme.typography.labelSmall, color = AppColors.Success)
            } else if (c.source == LayoutSource.RULES && c.sourceNote != null) {
                Text("${c.sourceNote}; the usual column names were used.", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
            }
        }

        Section("Account")
        Card {
            Text("A CSV file doesn't say which account it's from.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            c.targets.forEach { t ->
                Choice(
                    selected = (c.target as? Target.Existing)?.row?.bank_account_id == t.bank_account_id,
                    text = "${t.institution} · ${t.account_name ?: typeName(t.account_type)}",
                    onClick = { onTarget(Target.Existing(t)) },
                )
            }
            Choice(selected = c.target == Target.New, text = "A new account", onClick = { onTarget(Target.New) })
            if (c.target == Target.New) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NEW_TYPES.forEach { type ->
                        FilterChip(selected = c.newType == type, onClick = { onNewType(type) }, label = { Text(typeName(type)) })
                    }
                }
                OutlinedTextField(
                    value = c.newBank, onValueChange = onNewBank, label = { Text("Bank") },
                    placeholder = { Text("For example Chase") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = c.newLast4, onValueChange = onNewLast4, label = { Text("Last 4 of the account number") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = c.newLast4.isNotEmpty() && !c.newLast4Valid,
                )
            }
            if (layout.balance == null && c.target != null) {
                val owed = c.accountType == BankAccountType.CREDIT_CARD || c.accountType == BankAccountType.LOAN
                val last = c.reading.transactions.maxOfOrNull { it.date }
                OutlinedTextField(
                    value = c.balanceText, onValueChange = onBalance,
                    label = { Text(if (owed) "Amount you owe (optional)" else "Balance (optional)") },
                    supportingText = {
                        Text(
                            "The file has no balance column. Enter the bank's figure" + (last?.let { " on $it" } ?: "") +
                                " so the vault's balance matches; leave it empty to skip.",
                        )
                    },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), isError = !c.balanceValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
        }

        Section("Columns")
        Card {
            ColumnPicker("Date", names, layout.date, optional = false) { onLayout(layout.copy(date = it!!)) }
            Text("Dates are written as", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DateOrder.entries.forEach { o ->
                    FilterChip(selected = layout.dateOrder == o, onClick = { onLayout(layout.copy(dateOrder = o)) }, label = { Text(orderName(o)) })
                }
            }
            ColumnPicker("Posted date", names, layout.postDate, optional = true) { onLayout(layout.copy(postDate = it)) }
            ColumnPicker("Description", names, layout.description, optional = false) { onLayout(layout.copy(description = it!!)) }
            ColumnPicker("Category", names, layout.category, optional = true) { onLayout(layout.copy(category = it)) }
            ColumnPicker("Type", names, layout.type, optional = true) { onLayout(layout.copy(type = it)) }
            ColumnPicker("Memo", names, layout.memo, optional = true) { onLayout(layout.copy(memo = it)) }

            Choice(selected = layout.oneAmountColumn, text = "One amount column", onClick = {
                if (!layout.oneAmountColumn) onLayout(layout.copy(amount = layout.debit ?: layout.credit ?: 0, debit = null, credit = null))
            })
            Choice(selected = !layout.oneAmountColumn, text = "Separate money out and money in columns", onClick = {
                if (layout.oneAmountColumn) onLayout(layout.copy(debit = layout.amount, credit = null, amount = null))
            })
            if (layout.oneAmountColumn) {
                ColumnPicker("Amount", names, layout.amount, optional = false) { onLayout(layout.copy(amount = it)) }
                Text("In this file, money spent is shown as", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = !layout.moneyOutPositive, onClick = { onLayout(layout.copy(moneyOutPositive = false)) }, label = { Text("Negative (−25.00)") })
                    FilterChip(selected = layout.moneyOutPositive, onClick = { onLayout(layout.copy(moneyOutPositive = true)) }, label = { Text("Positive (25.00)") })
                }
            } else {
                ColumnPicker("Money out", names, layout.debit, optional = true) { onLayout(layout.copy(debit = it)) }
                ColumnPicker("Money in", names, layout.credit, optional = true) { onLayout(layout.copy(credit = it)) }
            }
            ColumnPicker("Balance", names, layout.balance, optional = true) { onLayout(layout.copy(balance = it)) }
        }

        Section("Preview")
        Card {
            val r = c.reading
            val newest = r.transactions.sortedByDescending { it.date }.take(PREVIEW_ROWS)
            if (newest.isEmpty()) {
                Text("No rows can be read with these columns.", style = MaterialTheme.typography.bodyMedium, color = AppColors.Error)
            }
            newest.forEach { t ->
                Column {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(t.date, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                        Text(t.description, style = MaterialTheme.typography.bodySmall, color = AppColors.BrandText, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(signed(t.amount), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold,
                            color = if (t.amount < 0) AppColors.BrandText else AppColors.Success)
                    }
                    val extra = listOfNotNull(t.postedDate?.let { "posted $it" }, t.category, t.bankType)
                    if (extra.isNotEmpty()) {
                        Text(extra.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                    }
                }
            }
            val n = r.transactions.size
            Text(
                "${if (n == 1) "1 transaction" else "$n transactions"}; money out shows with a minus sign." +
                    (if (r.unreadable > 0) " ${r.unreadable} row(s) can't be read with these columns." else "") +
                    (if (r.pending > 0) " ${r.pending} pending row(s) are left out." else ""),
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
            )
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppColors.LightSurface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = AppColors.BrandText, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun Choice(selected: Boolean, text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText)
    }
}

/** "Date: [Posting Date ▾]". An optional column can be set to none. */
@Composable
private fun ColumnPicker(label: String, names: List<String>, selected: Int?, optional: Boolean, onPick: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText, modifier = Modifier.weight(0.35f))
        Box(Modifier.weight(0.65f)) {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(selected?.let { names.getOrNull(it) } ?: "None", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                if (optional) DropdownMenuItem(text = { Text("None") }, onClick = { open = false; onPick(null) })
                names.forEachIndexed { i, name ->
                    DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onPick(i) })
                }
            }
        }
    }
}

private val NEW_TYPES = listOf(BankAccountType.CHECKING, BankAccountType.SAVINGS, BankAccountType.CREDIT_CARD)
private const val PREVIEW_ROWS = 5

private fun typeName(type: BankAccountType): String = when (type) {
    BankAccountType.CREDIT_CARD -> "Credit card"
    else -> type.name.lowercase().replaceFirstChar { it.uppercase() }
}

private fun orderName(o: DateOrder): String = when (o) {
    DateOrder.MDY -> "11/30/2026"
    DateOrder.DMY -> "30/11/2026"
    DateOrder.YMD -> "2026-11-30"
}

private fun signed(amount: Double): String {
    val f = NumberFormat.getNumberInstance(Locale.US).apply { minimumFractionDigits = 2; maximumFractionDigits = 2 }
    return (if (amount < 0) "−" else "+") + f.format(kotlin.math.abs(amount))
}
