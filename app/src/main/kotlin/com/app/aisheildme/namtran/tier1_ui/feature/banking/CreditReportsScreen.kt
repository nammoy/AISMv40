package com.app.aisheildme.namtran.tier1_ui.feature.banking

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.app.aisheildme.namtran.tier1_ui.designsystem.AppColors
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.ConfirmDialog
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.EmptyState
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.FullScreenLoader
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.RecordRow
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SettingsRow
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SimpleAppBar
import com.app.aisheildme.namtran.tier1_ui.feature.bankimport.readPickedFile
import com.app.aisheildme.namtran.tier2_vault.credit.CreditReports
import com.app.aisheildme.namtran.tier2_vault.credit.CreditScoreModels
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditAccountStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditInquiryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditReportAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditReportRow
import com.app.aisheildme.namtran.tier2_vault.data.repository.VaultUserRepository
import com.app.aisheildme.namtran.tier4_vendor.creditreport.CreditReportDraft
import com.app.aisheildme.namtran.tier4_vendor.creditreport.CreditReportException
import com.app.aisheildme.namtran.tier4_vendor.creditreport.CreditReportReader
import com.app.aisheildme.namtran.tier4_vendor.pdf.PdfText
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Locale
import javax.inject.Inject

/** Importing a credit report file: read, shown for review, then saved only after a yes. */
sealed interface ReportImport {
    data object Idle : ReportImport
    data object Reading : ReportImport
    data class Review(val draft: CreditReportDraft) : ReportImport
    data class Message(val title: String, val text: String) : ReportImport
}

/** One imported report opened: its accounts and inquiries. */
data class ReportDetail(val report: CreditReportRow, val accounts: List<CreditReportAccountEntity>, val inquiries: List<CreditInquiryEntity>)

/** Banking → Credit reports (step 2.1e): credit report PDFs read on the phone and kept in the vault. */
@HiltViewModel
class CreditReportsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val reports: CreditReports,
    private val users: VaultUserRepository,
) : ViewModel() {

    private val _list = MutableStateFlow<VaultList<CreditReportRow>>(VaultList.Loading)
    val list: StateFlow<VaultList<CreditReportRow>> = _list.asStateFlow()

    private val _import = MutableStateFlow<ReportImport>(ReportImport.Idle)
    val import: StateFlow<ReportImport> = _import.asStateFlow()

    private val _detail = MutableStateFlow<ReportDetail?>(null)
    val detail: StateFlow<ReportDetail?> = _detail.asStateFlow()

    init {
        reload()
    }

    private fun reload() {
        viewModelScope.launch {
            _list.value = try {
                val userId = users.currentUserId() ?: throw IllegalStateException("Please sign in first.")
                VaultList.Ready(reports.reports(userId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                VaultList.Problem(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun onFileChosen(uri: Uri?) {
        if (uri == null) return
        _import.value = ReportImport.Reading
        viewModelScope.launch {
            _import.value = try {
                val draft = withContext(Dispatchers.IO) {
                    val (name, bytes) = readPickedFile(context, uri)
                    CreditReportReader.read(PdfText.extract(context, bytes), name)
                }
                ReportImport.Review(draft)
            } catch (e: CancellationException) {
                throw e
            } catch (e: CreditReportException) {
                ReportImport.Message("Couldn't read the report", e.message ?: "The file couldn't be read.")
            } catch (e: Exception) {
                ReportImport.Message("Couldn't read the report", e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun save() {
        val review = _import.value as? ReportImport.Review ?: return
        _import.value = ReportImport.Reading
        viewModelScope.launch {
            _import.value = try {
                val userId = users.currentUserId() ?: throw IllegalStateException("Please sign in first.")
                val saved = reports.save(userId, review.draft)
                reload()
                ReportImport.Message(
                    if (saved.replaced) "Report replaced" else "Report saved",
                    "${saved.accounts} accounts, ${saved.inquiries} inquiries and ${saved.scores} scores saved in your vault." +
                        if (saved.replaced) " It replaced the earlier import of the same report." else "",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ReportImport.Message("Nothing was saved", e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun dismissImport() {
        _import.value = ReportImport.Idle
    }

    fun open(report: CreditReportRow) {
        viewModelScope.launch {
            runCatching {
                val userId = users.currentUserId() ?: return@launch
                _detail.value = ReportDetail(
                    report,
                    reports.accounts(userId, report.credit_report_snapshot_id),
                    reports.inquiries(userId, report.credit_report_snapshot_id),
                )
            }
        }
    }

    fun close() {
        _detail.value = null
    }

    fun delete(report: CreditReportRow) {
        viewModelScope.launch {
            runCatching {
                val userId = users.currentUserId() ?: return@launch
                reports.delete(userId, report.credit_report_snapshot_id)
                _detail.value = null
                reload()
            }
        }
    }
}

@Composable
fun CreditReportsScreen(
    onBack: () -> Unit,
    viewModel: CreditReportsViewModel = hiltViewModel(),
) {
    val list by viewModel.list.collectAsStateWithLifecycle()
    val import by viewModel.import.collectAsStateWithLifecycle()
    val detail by viewModel.detail.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { viewModel.onFileChosen(it) }

    ImportDialog(import, onSave = viewModel::save, onDismiss = viewModel::dismissImport)
    BackHandler(enabled = detail != null) { viewModel.close() }

    Scaffold(
        topBar = {
            SimpleAppBar(
                title = detail?.let { "${bureauLabel(it.report.bureau_name)} · ${it.report.report_date}" } ?: "Credit reports",
                onBack = { if (detail != null) viewModel.close() else onBack() },
            )
        },
        containerColor = AppColors.LightBackground,
    ) { padding ->
        val d = detail
        if (d != null) {
            ReportDetailList(d, Modifier.padding(padding), onDelete = { viewModel.delete(d.report) })
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                SettingsRow(
                    title = if (import == ReportImport.Reading) "Reading the report…" else "Import a credit report (PDF)",
                    subtitle = "Your free report from annualcreditreport.com or experian.com, read on this phone. Experian's layout is checked; Equifax and TransUnion are best effort.",
                    onClick = { if (import != ReportImport.Reading) picker.launch(arrayOf("application/pdf")) },
                )
            }
            when (val s = list) {
                VaultList.Loading -> item { FullScreenLoader() }
                is VaultList.Problem -> item { EmptyState(text = s.message) }
                is VaultList.Ready -> {
                    if (s.items.isEmpty()) {
                        item { EmptyState(text = "No credit reports yet.") }
                    } else {
                        items(s.items, key = { "report-${it.credit_report_snapshot_id}" }) { r ->
                            RecordRow(
                                title = "${bureauLabel(r.bureau_name)} report",
                                subtitle = "${r.report_date} · ${r.open_accounts} open of ${r.accounts} accounts · ${r.inquiries} inquir${if (r.inquiries == 1) "y" else "ies"}",
                                fallbackInitial = bureauLabel(r.bureau_name).take(1),
                                onClick = { viewModel.open(r) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportDialog(state: ReportImport, onSave: () -> Unit, onDismiss: () -> Unit) {
    when (state) {
        is ReportImport.Review -> {
            val d = state.draft
            val open = d.accounts.count { it.status == CreditAccountStatus.OPEN || it.status == CreditAccountStatus.DELINQUENT }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Save this ${bureauLabel(d.bureau)} report?", fontWeight = FontWeight.Bold) },
                text = {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        item {
                            Text(
                                "Report date ${d.reportDate}" + (if (!d.reportDateFound) " (not in the file: today)" else "") + "\n" +
                                    "${d.accounts.size} accounts ($open open) · ${d.inquiries.size} inquir${if (d.inquiries.size == 1) "y" else "ies"} · ${d.scores.size} scores",
                            )
                        }
                        if (d.scores.isNotEmpty()) {
                            item { Text("Scores", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp)) }
                            items(d.scores) { s -> Text("${CreditScoreModels.label(s.modelName, s.modelVersion)}: ${s.value} (${s.min}–${s.max})", style = MaterialTheme.typography.bodySmall) }
                        }
                        if (d.accounts.isNotEmpty()) {
                            item { Text("Accounts", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp)) }
                            items(d.accounts) { a ->
                                Text(
                                    "${a.creditor} · ${typeLabel(a.type.name)} · ${statusLabel(a.status)}" +
                                        (a.balance?.let { " · owes ${money0(it)}" } ?: "") +
                                        (a.creditLimit?.let { " of ${money0(it)}" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        if (d.inquiries.isNotEmpty()) {
                            item { Text("Inquiries", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp)) }
                            items(d.inquiries) { i -> Text("${i.date} · ${i.requester} · ${i.type.name.lowercase()}", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = onSave) { Text("Save", color = AppColors.BrandBlue) } },
                dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = AppColors.TextHint) } },
                containerColor = AppColors.LightSurface,
            )
        }
        is ReportImport.Message -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(state.title, fontWeight = FontWeight.Bold) },
            text = { Text(state.text) },
            confirmButton = { TextButton(onClick = onDismiss) { Text("OK", color = AppColors.BrandBlue) } },
            containerColor = AppColors.LightSurface,
        )
        ReportImport.Idle, ReportImport.Reading -> Unit
    }
}

@Composable
private fun ReportDetailList(d: ReportDetail, modifier: Modifier, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    if (confirm) {
        ConfirmDialog(
            title = "Delete this report?",
            message = "Its ${d.accounts.size} accounts and ${d.inquiries.size} inquiries will be removed from your vault. Scores it added stay in your score history.",
            confirmText = "Delete",
            onConfirm = { confirm = false; onDelete() },
            onDismiss = { confirm = false },
        )
    }
    val open = d.accounts.filter { it.account_status == CreditAccountStatus.OPEN || it.account_status == CreditAccountStatus.DELINQUENT }
    val limits = open.mapNotNull { it.credit_limit_amount }.sum()
    val cardBalances = open.filter { it.credit_limit_amount != null }.mapNotNull { it.balance_amount }.sum()
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
    ) {
        item {
            Text(
                "${open.size} open accounts, ${money0(open.mapNotNull { it.balance_amount }.sum())} owed in all." +
                    (if (limits > 0) " Credit used on cards and lines: ${money0(cardBalances)} of ${money0(limits)} (${Math.round(cardBalances * 100 / limits)}%)." else ""),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        items(d.accounts, key = { "account-${it.credit_report_account_id}" }) { a ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(a.creditor_name, style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText)
                    Text(
                        listOfNotNull(
                            a.masked_account_number, statusLabel(a.account_status ?: CreditAccountStatus.UNKNOWN),
                            a.opened_date?.let { "opened $it" }, a.closed_date?.let { "closed $it" },
                            a.credit_limit_amount?.let { "limit ${money0(it)}" }, a.monthly_payment_amount?.takeIf { it > 0 }?.let { "${money0(it)}/mo" },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.TextHint,
                    )
                }
                Text(a.balance_amount?.let(::money0) ?: "–", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = AppColors.BrandText)
            }
            HorizontalDivider(color = AppColors.LightBackground)
        }
        item { Text("Inquiries", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)) }
        if (d.inquiries.isEmpty()) item { Text("None", style = MaterialTheme.typography.bodySmall, color = AppColors.TextHint) }
        items(d.inquiries, key = { "inquiry-${it.credit_inquiry_id}" }) { i ->
            Text("${i.inquiry_date} · ${i.requester_name} · ${i.inquiry_type.name.lowercase()}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))
        }
        item {
            SettingsRow(
                title = "Delete this report",
                subtitle = "Removes its accounts and inquiries from your vault",
                onClick = { confirm = true },
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}

private fun typeLabel(name: String) = name.lowercase().replace('_', ' ')

private fun statusLabel(s: CreditAccountStatus) = when (s) {
    CreditAccountStatus.OPEN -> "open"
    CreditAccountStatus.CLOSED -> "closed"
    CreditAccountStatus.DELINQUENT -> "late"
    CreditAccountStatus.COLLECTION -> "collection"
    CreditAccountStatus.UNKNOWN -> "status unknown"
}

private fun money0(amount: Double): String = NumberFormat.getCurrencyInstance(Locale.US).apply { maximumFractionDigits = 0 }.format(amount)
