package com.app.aisheildme.namtran.tier1_ui.feature.insurance

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.app.aisheildme.namtran.tier1_ui.designsystem.AppColors
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.AppSnackbarHost
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.ConfirmDialog
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.CustomButton
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.CustomTextField
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.DetailCard
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.DetailLine
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.EmptyState
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.FormCard
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.FullScreenLoader
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.OptionChip
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.RecordRow
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SimpleAppBar
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClaimStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClaimType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceCoverageCategoryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NetworkType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.PremiumPaymentStatus
import com.app.aisheildme.namtran.tier2_vault.data.remote.dto.Money
import com.app.aisheildme.namtran.tier2_vault.data.repository.NewInsuranceClaim
import com.app.aisheildme.namtran.tier2_vault.data.repository.NewInsuranceCoverage
import com.app.aisheildme.namtran.tier2_vault.data.repository.NewInsurancePremium

/** "LONG_TERM_CARE" -> "Long term care" */
internal fun String.pretty(): String = lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }

private val HEALTH_LIKE = setOf("HEALTH", "DENTAL", "VISION", "PHARMACY")

// =====================================================================================
// Policy list
// =====================================================================================

@Composable
fun InsuranceScreen(
    onBack: () -> Unit,
    onAddPolicy: () -> Unit,
    onOpenPolicy: (Long) -> Unit,
    viewModel: InsuranceViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            SimpleAppBar(title = "Insurance", onBack = onBack) {
                IconButton(onClick = onAddPolicy) {
                    Icon(Icons.Default.Add, contentDescription = "Add policy", tint = AppColors.BrandBlue)
                }
            }
        },
        containerColor = AppColors.LightBackground,
    ) { padding ->
        when {
            state.isLoading -> FullScreenLoader(Modifier.padding(padding))
            state.policies.isEmpty() -> EmptyState(
                text = "No insurance policies yet.\nPolicies you add are stored only in your private vault on this device.",
                actionText = "Add a policy",
                onAction = onAddPolicy,
                modifier = Modifier.padding(padding),
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(state.policies, key = { it.insurance_policy_id }) { policy ->
                    RecordRow(
                        title = policy.provider_name,
                        subtitle = "${policy.policy_type_name.pretty()} · ${policy.plan_name} · #${policy.policy_number}",
                        trailingText = policy.policy_status.name.pretty(),
                        onClick = { onOpenPolicy(policy.insurance_policy_id) },
                    )
                }
            }
        }
    }
}

// =====================================================================================
// Add policy
// =====================================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddInsurancePolicyScreen(
    onBack: () -> Unit,
    onSaved: (Long) -> Unit,
    viewModel: AddInsurancePolicyViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val form = state.form

    LaunchedEffect(Unit) { viewModel.saved.collect(onSaved) }
    LaunchedEffect(state.error) { state.error?.let { snackbarHostState.showSnackbar(it) } }

    Scaffold(
        topBar = { SimpleAppBar(title = "Add Policy", onBack = onBack) },
        snackbarHost = { AppSnackbarHost(snackbarHostState, isError = true) },
        containerColor = AppColors.LightBackground,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FormCard(title = "Type of insurance") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.policyTypes.forEach { type ->
                        OptionChip(
                            label = type.policy_type_name.pretty(),
                            selected = form.policyTypeName == type.policy_type_name,
                            onClick = { viewModel.update { it.copy(policyTypeName = type.policy_type_name) } },
                        )
                    }
                }
            }

            FormCard(title = "Insurance company") {
                CustomTextField(
                    label = "Company name",
                    value = form.providerName,
                    onValueChange = { v -> viewModel.update { it.copy(providerName = v) } },
                    placeholder = "e.g. Blue Cross",
                )
                Spacer(Modifier.height(12.dp))
                CustomTextField(
                    label = "Member services phone (optional)",
                    value = form.providerPhone,
                    onValueChange = { v -> viewModel.update { it.copy(providerPhone = v) } },
                    keyboardType = KeyboardType.Phone,
                )
            }

            FormCard(title = "Plan") {
                CustomTextField(
                    label = "Plan name",
                    value = form.planName,
                    onValueChange = { v -> viewModel.update { it.copy(planName = v) } },
                    placeholder = "e.g. Gold PPO 1500",
                )
                Spacer(Modifier.height(12.dp))
                CustomTextField(
                    label = "Plan code (optional)",
                    value = form.planCode,
                    onValueChange = { v -> viewModel.update { it.copy(planCode = v) } },
                )
                if (form.policyTypeName in HEALTH_LIKE) {
                    Spacer(Modifier.height(12.dp))
                    Text("Network", style = MaterialTheme.typography.bodySmall, color = AppColors.BlackText)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(NetworkType.HMO, NetworkType.PPO, NetworkType.EPO, NetworkType.POS, NetworkType.HDHP)
                            .forEach { net ->
                                OptionChip(
                                    label = net.name,
                                    selected = form.networkType == net,
                                    onClick = {
                                        viewModel.update {
                                            it.copy(networkType = if (it.networkType == net) null else net)
                                        }
                                    },
                                )
                            }
                    }
                }
            }

            FormCard(title = "Policy") {
                CustomTextField(
                    label = "Policy / member ID",
                    value = form.policyNumber,
                    onValueChange = { v -> viewModel.update { it.copy(policyNumber = v) } },
                )
                Spacer(Modifier.height(12.dp))
                CustomTextField(
                    label = "Group number (optional)",
                    value = form.groupNumber,
                    onValueChange = { v -> viewModel.update { it.copy(groupNumber = v) } },
                )
                Spacer(Modifier.height(12.dp))
                CustomTextField(
                    label = "Coverage start date",
                    value = form.coverageStartDate,
                    onValueChange = { v -> viewModel.update { it.copy(coverageStartDate = v) } },
                    placeholder = "YYYY-MM-DD",
                    keyboardType = KeyboardType.Number,
                )
                Spacer(Modifier.height(12.dp))
                CustomTextField(
                    label = "Coverage end date (optional)",
                    value = form.coverageEndDate,
                    onValueChange = { v -> viewModel.update { it.copy(coverageEndDate = v) } },
                    placeholder = "YYYY-MM-DD",
                    keyboardType = KeyboardType.Number,
                )
            }

            CustomButton(title = "Save policy", isLoading = state.isSaving, onClick = viewModel::save)
            Spacer(Modifier.height(24.dp))
        }
    }
}

// =====================================================================================
// Policy detail: coverage, premiums, claims
// =====================================================================================

private enum class AddDialog { Coverage, Premium, Claim }

@Composable
fun InsurancePolicyDetailScreen(
    onBack: () -> Unit,
    onDeleted: () -> Unit,
    viewModel: InsurancePolicyDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var dialog by remember { mutableStateOf<AddDialog?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.messages.collect { snackbarHostState.showSnackbar(it) } }
    LaunchedEffect(Unit) { viewModel.deleted.collect { onDeleted() } }

    Scaffold(
        topBar = {
            SimpleAppBar(title = "Policy", onBack = onBack) {
                if (state.policy != null) {
                    IconButton(onClick = { confirmDelete = true }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete policy", tint = AppColors.Error)
                    }
                }
            }
        },
        snackbarHost = { AppSnackbarHost(snackbarHostState, isError = true) },
        containerColor = AppColors.LightBackground,
    ) { padding ->
        val policy = state.policy
        if (state.isLoading) {
            FullScreenLoader(Modifier.padding(padding))
            return@Scaffold
        }
        if (policy == null) {
            EmptyState(
                text = "This policy is no longer available.",
                actionText = "Go back",
                onAction = onBack,
                modifier = Modifier.padding(padding),
            )
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DetailCard {
                DetailLine("Insurer", policy.provider_name, emphasised = true)
                DetailLine("Plan", policy.plan_name)
                DetailLine("Type", policy.policy_type_name.pretty())
                policy.network_type?.let { DetailLine("Network", it.name) }
                DetailLine("Policy #", policy.policy_number)
                policy.group_number?.let { DetailLine("Group #", it) }
                DetailLine(
                    "Coverage",
                    policy.coverage_start_date + " → " + (policy.coverage_end_date ?: "ongoing"),
                )
                DetailLine("Status", policy.policy_status.name.pretty())
                policy.provider_phone?.let { DetailLine("Member services", it) }
            }

            Section(title = "Coverage", onAdd = { dialog = AddDialog.Coverage }) {
                if (state.coverage.isEmpty()) Hint("Add deductibles, copays and limits.")
                state.coverage.forEach { c ->
                    ItemRow(
                        title = c.coverage_name,
                        subtitle = listOfNotNull(
                            c.category_name.pretty(),
                            c.deductible_amount?.let { "Deductible ${Money.dollars(it)}" },
                            c.copay_amount?.let { "Copay ${Money.dollars(it)}" },
                            c.coverage_limit_amount?.let { "Limit ${Money.dollars(it)}" },
                        ).joinToString(" · "),
                        onDelete = { viewModel.deleteCoverage(c.insurance_policy_coverage_id) },
                    )
                }
            }

            Section(title = "Premiums", onAdd = { dialog = AddDialog.Premium }) {
                if (state.premiums.isEmpty()) Hint("Track what you pay and when it's due. Tap a premium to mark it paid.")
                state.premiums.forEach { p ->
                    ItemRow(
                        title = "${Money.dollars(p.premium_amount)} · ${p.payment_status.name.pretty()}",
                        subtitle = "${p.billing_period_start} → ${p.billing_period_end}" +
                            (p.payment_due_date?.let { " · due $it" } ?: ""),
                        highlight = p.payment_status == PremiumPaymentStatus.PAID,
                        onClick = { viewModel.togglePremiumPaid(p) },
                        onDelete = { viewModel.deletePremium(p.insurance_premium_id) },
                    )
                }
            }

            Section(title = "Claims", onAdd = { dialog = AddDialog.Claim }) {
                if (state.claims.isEmpty()) Hint("No claims recorded.")
                state.claims.forEach { c ->
                    ItemRow(
                        title = "#${c.claim_number} · ${c.claim_status.name.pretty()}",
                        subtitle = listOfNotNull(
                            c.claim_type.name.pretty(),
                            c.service_date,
                            c.billed_amount?.takeIf { it > 0 }?.let { "Billed ${Money.dollars(it)}" },
                            c.paid_amount?.takeIf { it > 0 }?.let { "Paid ${Money.dollars(it)}" },
                        ).joinToString(" · "),
                        onDelete = { viewModel.deleteClaim(c.insurance_claim_id) },
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    val close: (Boolean) -> Unit = { ok -> if (ok) dialog = null }
    when (dialog) {
        AddDialog.Coverage -> CoverageDialog(categories, onDismiss = { dialog = null }) {
            viewModel.addCoverage(it, close)
        }
        AddDialog.Premium -> PremiumDialog(onDismiss = { dialog = null }) { viewModel.addPremium(it, close) }
        AddDialog.Claim -> ClaimDialog(
            defaultType = defaultClaimType(state.policy?.policy_type_name),
            onDismiss = { dialog = null },
        ) { viewModel.addClaim(it, close) }
        null -> Unit
    }

    if (confirmDelete) {
        ConfirmDialog(
            title = "Delete policy?",
            message = "This removes the policy with its coverage, premiums, claims and documents from your vault.",
            confirmText = "Delete",
            onConfirm = { confirmDelete = false; viewModel.deletePolicy() },
            onDismiss = { confirmDelete = false },
        )
    }
}

private fun defaultClaimType(policyType: String?): ClaimType =
    ClaimType.entries.firstOrNull { it.name == policyType } ?: ClaimType.MEDICAL

// ------------------------------------------------------------------ small building blocks

@Composable
private fun Section(title: String, onAdd: () -> Unit, content: @Composable () -> Unit) {
    DetailCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = AppColors.BrandText,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAdd) { Text("Add", color = AppColors.BrandBlue, fontWeight = FontWeight.SemiBold) }
        }
        content()
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = AppColors.TextHint)
}

@Composable
private fun ItemRow(
    title: String,
    subtitle: String,
    onDelete: () -> Unit,
    onClick: (() -> Unit)? = null,
    highlight: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (highlight) AppColors.BrandBlue else AppColors.BrandText,
            )
            if (subtitle.isNotEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.labelMedium, color = AppColors.TextHint)
            }
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Default.Close, contentDescription = "Remove", tint = AppColors.TextHint)
        }
    }
}

/** Minimal labelled-field dialog used by the three "Add" actions. */
@Composable
private fun FieldsDialog(
    title: String,
    fields: List<Pair<String, KeyboardType>>,
    onDismiss: () -> Unit,
    extra: @Composable () -> Unit = {},
    onSubmit: (List<String>) -> Unit,
) {
    val values = remember { mutableStateListOf(*Array(fields.size) { "" }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                extra()
                fields.forEachIndexed { i, (label, type) ->
                    OutlinedTextField(
                        value = values[i],
                        onValueChange = { values[i] = it },
                        label = { Text(label) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = type),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(values.toList()) }) {
                Text("Save", color = AppColors.BrandBlue, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = AppColors.TextHint) } },
        containerColor = AppColors.LightSurface,
    )
}

private fun String.money(): Double? = trim().removePrefix("$").replace(",", "").toDoubleOrNull()

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CoverageDialog(
    categories: List<InsuranceCoverageCategoryEntity>,
    onDismiss: () -> Unit,
    onSubmit: (NewInsuranceCoverage) -> Unit,
) {
    var categoryId by remember { mutableStateOf(categories.firstOrNull()?.insurance_coverage_category_id) }
    FieldsDialog(
        title = "Add coverage",
        fields = listOf(
            "Name (e.g. Office visits)" to KeyboardType.Text,
            "Deductible $ (optional)" to KeyboardType.Decimal,
            "Copay $ (optional)" to KeyboardType.Decimal,
            "Limit $ (optional)" to KeyboardType.Decimal,
        ),
        onDismiss = onDismiss,
        extra = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                categories.forEach { c ->
                    OptionChip(
                        label = c.category_name.pretty(),
                        selected = categoryId == c.insurance_coverage_category_id,
                        onClick = { categoryId = c.insurance_coverage_category_id },
                    )
                }
            }
        },
    ) { v ->
        categoryId?.let {
            onSubmit(NewInsuranceCoverage(it, v[0], limit = v[3].money(), deductible = v[1].money(), copay = v[2].money()))
        }
    }
}

@Composable
private fun PremiumDialog(onDismiss: () -> Unit, onSubmit: (NewInsurancePremium) -> Unit) {
    FieldsDialog(
        title = "Add premium",
        fields = listOf(
            "Amount $" to KeyboardType.Decimal,
            "Period start (YYYY-MM-DD)" to KeyboardType.Number,
            "Period end (YYYY-MM-DD)" to KeyboardType.Number,
            "Due date (optional)" to KeyboardType.Number,
        ),
        onDismiss = onDismiss,
    ) { v ->
        onSubmit(NewInsurancePremium(periodStart = v[1], periodEnd = v[2], amount = v[0].money() ?: -1.0, dueDate = v[3]))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClaimDialog(defaultType: ClaimType, onDismiss: () -> Unit, onSubmit: (NewInsuranceClaim) -> Unit) {
    var status by remember { mutableStateOf(ClaimStatus.SUBMITTED) }
    FieldsDialog(
        title = "Add claim",
        fields = listOf(
            "Claim number" to KeyboardType.Text,
            "Service date (YYYY-MM-DD, optional)" to KeyboardType.Number,
            "Billed $ (optional)" to KeyboardType.Decimal,
            "Paid $ (optional)" to KeyboardType.Decimal,
        ),
        onDismiss = onDismiss,
        extra = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(ClaimStatus.SUBMITTED, ClaimStatus.IN_REVIEW, ClaimStatus.APPROVED, ClaimStatus.DENIED, ClaimStatus.PAID)
                    .forEach { s -> OptionChip(s.name.pretty(), selected = status == s, onClick = { status = s }) }
            }
        },
    ) { v ->
        onSubmit(NewInsuranceClaim(v[0], defaultType, v[1], v[2].money(), v[3].money(), status))
    }
}
