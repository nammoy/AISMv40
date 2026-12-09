package com.app.aisheildme.namtran.tier1_ui.feature.banking

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.app.aisheildme.namtran.tier1_ui.designsystem.AppColors
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.ConfirmDialog
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.EmptyState
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.FullScreenLoader
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SettingsRow
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SimpleAppBar
import com.app.aisheildme.namtran.tier2_vault.credit.CreditScoreModels
import com.app.aisheildme.namtran.tier2_vault.credit.CreditScores
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditBureauName
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditScoreRow
import com.app.aisheildme.namtran.tier2_vault.data.repository.VaultUserRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

/** Banking → Credit scores: the scores the user typed in, newest first (step 2.1e). */
@HiltViewModel
class CreditScoresViewModel @Inject constructor(
    private val credit: CreditScores,
    private val users: VaultUserRepository,
) : ViewModel() {

    private val _scores = MutableStateFlow<VaultList<CreditScoreRow>>(VaultList.Loading)
    val scores: StateFlow<VaultList<CreditScoreRow>> = _scores.asStateFlow()

    /** A message after a save or a refused entry; null when none. */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        reload()
    }

    private fun reload() {
        viewModelScope.launch {
            _scores.value = try {
                val userId = users.currentUserId() ?: throw IllegalStateException("Please sign in first.")
                VaultList.Ready(credit.scores(userId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                VaultList.Problem(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Saves a typed score; returns false (with a message) when it isn't valid, so the dialog stays open. */
    fun add(value: String, bureau: CreditBureauName, model: CreditScoreModels.Model, date: String, source: String, done: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = try {
                val userId = users.currentUserId() ?: throw IllegalStateException("Please sign in first.")
                val number = value.trim().toLongOrNull() ?: throw IllegalArgumentException("Type the score as a number, like 742.")
                val replaced = credit.add(userId, number, bureau, model, date.trim(), source)
                _message.value = if (replaced) "Replaced the ${model.label} score for that day." else null
                reload()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = e.message ?: "The score couldn't be saved."
                false
            }
            done(ok)
        }
    }

    fun delete(row: CreditScoreRow) {
        viewModelScope.launch {
            runCatching {
                val userId = users.currentUserId() ?: return@launch
                credit.delete(userId, row.credit_score_history_id)
                reload()
            }
        }
    }

    fun clearMessage() {
        _message.value = null
    }
}

@Composable
fun CreditScoresScreen(
    onBack: () -> Unit,
    viewModel: CreditScoresViewModel = hiltViewModel(),
) {
    val scores by viewModel.scores.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<CreditScoreRow?>(null) }

    if (adding) {
        AddScoreDialog(
            error = message,
            onSave = { value, bureau, model, date, source ->
                viewModel.add(value, bureau, model, date, source) { ok -> if (ok) adding = false }
            },
            onDismiss = { adding = false; viewModel.clearMessage() },
        )
    }
    deleting?.let { row ->
        ConfirmDialog(
            title = "Delete this score?",
            message = "${row.score_value} (${row.modelLabel}, ${bureauLabel(row.bureau_name)}) from ${row.score_date} will be removed from your vault.",
            confirmText = "Delete",
            onConfirm = { deleting = null; viewModel.delete(row) },
            onDismiss = { deleting = null },
        )
    }

    Scaffold(
        topBar = { SimpleAppBar(title = "Credit scores", onBack = onBack) },
        containerColor = AppColors.LightBackground,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
        ) {
            item {
                SettingsRow(
                    title = "Add a score",
                    subtitle = "From Credit Karma, your bank's app or a card statement: the number, bureau, model and date",
                    onClick = { viewModel.clearMessage(); adding = true },
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            if (!adding) {
                message?.let { item { Text(it, style = MaterialTheme.typography.bodySmall, color = AppColors.TextHint, modifier = Modifier.padding(bottom = 8.dp)) } }
            }
            when (val s = scores) {
                VaultList.Loading -> item { FullScreenLoader() }
                is VaultList.Problem -> item { EmptyState(text = s.message) }
                is VaultList.Ready -> {
                    if (s.items.isEmpty()) {
                        item { EmptyState(text = "No credit scores yet. Add the one your bank or Credit Karma shows.") }
                    } else {
                        item {
                            Text(
                                "Tap a score to delete it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.TextHint,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                        items(s.items, key = { it.credit_score_history_id }) { row ->
                            val previous = s.items.firstOrNull {
                                it.score_date < row.score_date && it.bureau_name == row.bureau_name && it.modelLabel == row.modelLabel
                            }
                            ScoreLine(row, previous, onClick = { deleting = row })
                            HorizontalDivider(color = AppColors.LightBackground)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScoreLine(row: CreditScoreRow, previous: CreditScoreRow?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("${row.modelLabel} · ${bureauLabel(row.bureau_name)}", style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText)
            Text(
                row.score_date + (row.source_reference?.let { " · $it" } ?: "") +
                    (previous?.let { p -> (row.score_value - p.score_value).let { d -> if (d == 0L) " · no change" else " · ${if (d > 0) "+" else ""}$d since ${p.score_date}" } } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.TextHint,
            )
        }
        Text(row.score_value.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = AppColors.BrandText)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddScoreDialog(
    error: String?,
    onSave: (String, CreditBureauName, CreditScoreModels.Model, String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember { mutableStateOf("") }
    var bureau by remember { mutableStateOf(CreditBureauName.TRANSUNION) }
    var model by remember { mutableStateOf(CreditScoreModels.choices.first()) }
    var date by remember { mutableStateOf(LocalDate.now().toString()) }
    var source by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a credit score", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { v -> value = v.filter(Char::isDigit).take(3) },
                    label = { Text("Score (300–850)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Text("Bureau", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CreditBureauName.entries.forEach { b ->
                        FilterChip(selected = bureau == b, onClick = { bureau = b }, label = { Text(bureauLabel(b)) })
                    }
                }
                Text("Model (Credit Karma and most bank apps: VantageScore 3.0)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CreditScoreModels.choices.forEach { m ->
                        FilterChip(selected = model == m, onClick = { model = m }, label = { Text(if (m.version == null) "FICO (not sure which)" else m.label) })
                    }
                }
                OutlinedTextField(
                    value = date,
                    onValueChange = { date = it.take(10) },
                    label = { Text("Date (YYYY-MM-DD)") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = source,
                    onValueChange = { source = it.take(60) },
                    label = { Text("Where you saw it (optional)") },
                    placeholder = { Text("Credit Karma") },
                    singleLine = true,
                )
                error?.let { Text(it, color = AppColors.Error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value, bureau, model, date, source) }) { Text("Save", color = AppColors.BrandBlue) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = AppColors.TextHint) } },
        containerColor = AppColors.LightSurface,
    )
}

internal fun bureauLabel(b: CreditBureauName): String = when (b) {
    CreditBureauName.TRANSUNION -> "TransUnion"
    CreditBureauName.EQUIFAX -> "Equifax"
    CreditBureauName.EXPERIAN -> "Experian"
    CreditBureauName.OTHER -> "Other / not sure"
}
