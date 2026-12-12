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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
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
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.EmptyState
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.FullScreenLoader
import com.app.aisheildme.namtran.tier2_vault.bankimport.BankFileImporter
import com.app.aisheildme.namtran.tier2_vault.bankimport.BankTransactionRules
import com.app.aisheildme.namtran.tier2_vault.bankimport.SpendingChoice
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CommerceDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RuleScope
import com.app.aisheildme.namtran.tier3_negotiator.agents.banking.FinancialClassificationAgent
import com.app.aisheildme.namtran.tier2_vault.data.repository.VaultUserRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

/** How the Banking agent counts a payee's (or one transaction's) money out. */
enum class SpendingLabel(val text: String) {
    PERSONAL("Personal spending"),
    BUSINESS("Business spending"),
    NOT_SPENDING("Not spending"),
    MIXED("Mixed"),
}

/** The label for [rows] (one payee's money out), by the same rule the Banking agent uses. */
fun labelOf(rows: List<BankTransactionRow>): SpendingLabel {
    val labels = rows.mapTo(HashSet()) { t ->
        when {
            !BankTransactionRules.isSpending(t) -> SpendingLabel.NOT_SPENDING
            t.purpose == BankAccountUse.BUSINESS -> SpendingLabel.BUSINESS
            else -> SpendingLabel.PERSONAL
        }
    }
    return labels.singleOrNull() ?: SpendingLabel.MIXED
}

/** One payee's money out on the Review payees screen. */
data class PayeeGroup(
    val payee: String,
    val count: Int,
    val total: Double,
    val label: SpendingLabel,
    /** Any one of its transactions: marking it with "same payee" marks them all. */
    val anyTransactionId: Long,
)

/**
 * Banking → Review payees: the last [DAYS] days' money out, grouped by payee, largest first, so the
 * user can say what is personal, business or not spending at all (transfers, loan and card payments)
 * before asking the Banking agent. A choice applies to every transaction from that payee and to
 * later imports from it.
 */
@HiltViewModel
class BankPayeeReviewViewModel @Inject constructor(
    private val commerce: CommerceDao,
    private val users: VaultUserRepository,
    private val importer: BankFileImporter,
    private val classifier: FinancialClassificationAgent,
) : ViewModel() {

    private val _payees = MutableStateFlow<VaultList<PayeeGroup>>(VaultList.Loading)
    val payees: StateFlow<VaultList<PayeeGroup>> = _payees.asStateFlow()

    private val _editing = MutableStateFlow<PayeeGroup?>(null)
    val editing: StateFlow<PayeeGroup?> = _editing.asStateFlow()

    init {
        reload()
    }

    private fun reload() {
        viewModelScope.launch {
            _payees.value = try {
                val userId = users.currentUserId() ?: throw IllegalStateException("Please sign in first.")
                val today = LocalDate.now()
                val rows = commerce.bankTransactions(userId, today.minusDays(DAYS).toString(), today.plusDays(1).toString())
                    .filter { it.amount < 0 && it.description != BankFileImporter.ADJUSTMENT_DESCRIPTION }
                VaultList.Ready(
                    rows.groupBy { it.payee }
                        .map { (payee, list) -> PayeeGroup(payee, list.size, -list.sumOf { it.amount }, labelOf(list), list.first().banking_transaction_id) }
                        .sortedByDescending { it.total },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                VaultList.Problem(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun edit(group: PayeeGroup) {
        _editing.value = group
    }

    fun dismiss() {
        _editing.value = null
    }

    fun classify(choice: SpendingChoice) {
        val group = _editing.value ?: return
        _editing.value = null
        viewModelScope.launch {
            runCatching {
                val userId = users.currentUserId() ?: return@launch
                classifier.choose(userId, group.anyTransactionId, choice.categoryId, RuleScope.PAYEE)
                reload()
            }
        }
    }

    companion object {
        const val DAYS = 90L
    }
}

@Composable
fun BankPayeeReviewScreen(
    onBack: () -> Unit,
    viewModel: BankPayeeReviewViewModel = hiltViewModel(),
) {
    val payees by viewModel.payees.collectAsStateWithLifecycle()
    val editing by viewModel.editing.collectAsStateWithLifecycle()
    editing?.let { g ->
        ClassifyDialog(
            payee = g.payee,
            detail = "${if (g.count == 1) "1 transaction" else "${g.count} transactions"} · ${money(-g.total)} in the last 3 months",
            current = g.label,
            others = 0,
            onChoose = { choice, _ -> viewModel.classify(choice) },
            onDismiss = viewModel::dismiss,
            appliesToAll = true,
        )
    }
    var filter by remember { mutableStateOf<SpendingLabel?>(null) }

    Scaffold(
        topBar = { com.app.aisheildme.namtran.tier1_ui.designsystem.component.SimpleAppBar(title = "Review payees", onBack = onBack) },
        containerColor = AppColors.LightBackground,
    ) { padding ->
        when (val s = payees) {
            VaultList.Loading -> FullScreenLoader(Modifier.padding(padding))
            is VaultList.Problem -> EmptyState(text = s.message, modifier = Modifier.padding(padding))
            is VaultList.Ready -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
            ) {
                item {
                    Text(
                        "Money out in the last 3 months by payee, largest first. Tap a payee to say whether it's " +
                            "personal spending, business spending, or not spending (a transfer, loan or card payment). " +
                            "Your choice covers all its transactions and future imports, and the Banking agent counts by it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.TextHint,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                if (s.items.isEmpty()) {
                    item { EmptyState(text = "No money out in the last 3 months.") }
                } else {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                            listOf(null, SpendingLabel.PERSONAL, SpendingLabel.BUSINESS, SpendingLabel.NOT_SPENDING).forEach { l ->
                                FilterChip(
                                    selected = filter == l,
                                    onClick = { filter = l },
                                    label = { Text(when (l) { null -> "All"; SpendingLabel.PERSONAL -> "Personal"; SpendingLabel.BUSINESS -> "Business"; else -> "Not spending" }) },
                                )
                            }
                        }
                    }
                    items(s.items.filter { filter == null || it.label == filter }, key = { it.payee }) { g ->
                        Row(
                            Modifier.fillMaxWidth().clickable { viewModel.edit(g) }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(g.payee, style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText)
                                Text(
                                    "${g.label.text} · ${if (g.count == 1) "1 transaction" else "${g.count} transactions"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (g.label == SpendingLabel.NOT_SPENDING) AppColors.TextHint else AppColors.BrandBlue,
                                )
                            }
                            Text(money(-g.total), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = AppColors.BrandText)
                        }
                        HorizontalDivider(color = AppColors.LightBackground)
                    }
                }
            }
        }
    }
}

/**
 * Personal spending, business spending or not spending, for one transaction or (with [appliesToAll])
 * a whole payee. For one transaction with [others] more from its payee, a box (ticked by default)
 * applies it to those too and remembers it for future imports.
 */
@Composable
fun ClassifyDialog(
    payee: String,
    detail: String,
    current: SpendingLabel,
    others: Int,
    onChoose: (SpendingChoice, Boolean) -> Unit,
    onDismiss: () -> Unit,
    appliesToAll: Boolean = false,
) {
    var samePayee by remember(payee) { mutableStateOf(others > 0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(payee, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (current == SpendingLabel.MIXED) "$detail\nNow: mixed (some of each)" else detail,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (appliesToAll) {
                    Text("Applies to all from this payee, now and in future imports.", style = MaterialTheme.typography.bodySmall, color = AppColors.TextHint)
                }
                if (others > 0) {
                    Row(Modifier.fillMaxWidth().clickable { samePayee = !samePayee }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = samePayee, onCheckedChange = { samePayee = it })
                        Text("Also the ${if (others == 1) "other transaction" else "$others other transactions"} from this payee, and future imports")
                    }
                }
                androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 2.dp))
                ChoiceButton("Personal expense", "Your own spending: food, home, car, shopping", current == SpendingLabel.PERSONAL) {
                    onChoose(SpendingChoice.PERSONAL, samePayee)
                }
                ChoiceButton("Business expense", "Spent for your business. Kept apart from your personal spending", current == SpendingLabel.BUSINESS) {
                    onChoose(SpendingChoice.BUSINESS, samePayee)
                }
                ChoiceButton("Not spending", "Money moved between your own accounts: a transfer, or a card or loan payment", current == SpendingLabel.NOT_SPENDING) {
                    onChoose(SpendingChoice.NOT_SPENDING, samePayee)
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = AppColors.TextHint) } },
        containerColor = AppColors.LightSurface,
    )
}

@Composable
private fun ChoiceButton(title: String, subtitle: String, isCurrent: Boolean, onClick: () -> Unit) {
    // Each choice in its own box, so its explanation can't be read as the next one's.
    androidx.compose.material3.Surface(
        onClick = onClick,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(if (isCurrent) 2.dp else 1.dp, if (isCurrent) AppColors.BrandBlue else AppColors.TextHint.copy(alpha = 0.4f)),
        color = AppColors.LightSurface,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                if (isCurrent) "✓ $title (now)" else title,
                style = MaterialTheme.typography.bodyLarge, color = AppColors.BrandBlue, fontWeight = FontWeight.SemiBold,
            )
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = AppColors.TextHint)
        }
    }
}
