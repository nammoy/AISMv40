package com.app.aisheildme.namtran.tier1_ui.feature.agentlab

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.app.aisheildme.namtran.tier1_ui.designsystem.AppColors
import com.app.aisheildme.namtran.tier1_ui.designsystem.component.SimpleAppBar
import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAiStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ExecutionLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ExecutionStatus
import com.app.aisheildme.namtran.tier3_negotiator.router.RouteSource
import java.util.Locale

/**
 * Debug builds only (reached from Profile → "Agent Lab"). Type a sentence and see the route the
 * app's router picks and who picked it (rules or Gemini Nano), the orchestrator's updates, and the
 * audit rows the policy gate wrote.
 */
@Composable
fun AgentLabScreen(
    onBack: () -> Unit,
    viewModel: AgentLabViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Scaffold(
        topBar = { SimpleAppBar(title = "Agent Lab", onBack = onBack) },
        containerColor = AppColors.LightBackground,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            item {
                Text(
                    "Debug build only. Tests the Phase 1 router (rules, then Gemini Nano when unsure), " +
                        "the orchestrator, the policy gate and the Healthcare agent. Other industries get the " +
                        "\"can't help yet\" reply until Phase 2.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray,
                )
            }

            item {
                NanoStatusRow(
                    status = state.nanoStatus,
                    detail = state.nanoDetail,
                    downloading = state.downloading,
                    onDownload = viewModel::downloadModel,
                    onRefresh = viewModel::refreshNanoStatus,
                )
            }

            item {
                CatalogRow(
                    ok = state.catalogOk,
                    summary = state.catalogSummary,
                    issues = state.catalogIssues,
                    busy = state.catalogBusy,
                    onReload = viewModel::reloadCatalog,
                )
            }

            item {
                SampleDataRow(
                    hasSample = state.hasSampleData,
                    message = state.sampleMessage,
                    busy = state.sampleBusy,
                    onAdd = viewModel::addSampleData,
                    onRemove = viewModel::removeSampleData,
                )
            }

            if (!state.signedIn) {
                item { Text("Sign in first: tasks and audit rows belong to the signed-in user.", color = AppColors.Error) }
            }

            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.input,
                        onValueChange = viewModel::onInputChange,
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Ask something…") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { viewModel.send() }),
                    )
                    Button(onClick = viewModel::send, enabled = !state.running && state.input.isNotBlank()) {
                        if (state.running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        else Text("Route")
                    }
                }
            }

            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(AgentLabViewModel.SAMPLES) { sample ->
                        AssistChip(onClick = { viewModel.useSample(sample) }, label = { Text(sample) }, enabled = !state.running)
                    }
                }
            }

            items(state.runs, key = { it.id }) { run -> RunCard(run) }

            item {
                Spacer(Modifier.height(8.dp))
                Text("Audit log (newest ${AgentLabViewModel.AUDIT_ROWS})", style = MaterialTheme.typography.titleSmall, color = AppColors.BrandText)
            }
            if (state.audit.isEmpty()) {
                item { Text("No decisions logged yet.", style = MaterialTheme.typography.bodySmall, color = Color.Gray) }
            }
            items(state.audit, key = { it.ai_request_id }) { row -> AuditRow(row) }

            item {
                Spacer(Modifier.height(8.dp))
                Text("Execution log (newest ${AgentLabViewModel.STEP_ROWS} steps)", style = MaterialTheme.typography.titleSmall, color = AppColors.BrandText)
            }
            if (state.steps.isEmpty()) {
                item { Text("No workflow steps logged yet.", style = MaterialTheme.typography.bodySmall, color = Color.Gray) }
            }
            items(state.steps, key = { "step-${it.execution_id}" }) { row -> StepRow(row) }
        }
    }
}

@Composable
private fun NanoStatusRow(
    status: OnDeviceAiStatus?,
    detail: String,
    downloading: Boolean,
    onDownload: () -> Unit,
    onRefresh: () -> Unit,
) {
    val color = when (status) {
        OnDeviceAiStatus.Ready -> AppColors.Success
        OnDeviceAiStatus.Downloadable, OnDeviceAiStatus.Downloading -> AppColors.Warning
        OnDeviceAiStatus.Unavailable -> AppColors.Error
        null -> Color.Gray
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Tag("NANO", color)
        Text(detail, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        when {
            downloading -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            status == OnDeviceAiStatus.Downloadable -> TextButton(onClick = onDownload) { Text("Download") }
            else -> TextButton(onClick = onRefresh) { Text("Refresh") }
        }
    }
}

/** The agent framework's configuration: what was loaded from the seed files, and any problems. */
@Composable
private fun CatalogRow(
    ok: Boolean?,
    summary: String,
    issues: List<String>,
    busy: Boolean,
    onReload: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tag("CONFIG", when (ok) { true -> AppColors.Success; false -> AppColors.Error; null -> Color.Gray })
            Text(summary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else TextButton(onClick = onReload) { Text("Reload") }
        }
        if (issues.isEmpty() && ok == true) {
            Text("No problems found.", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
        }
        issues.take(MAX_ISSUES).forEach { issue ->
            Text(
                issue,
                style = MaterialTheme.typography.labelSmall,
                color = if (issue.startsWith("ERROR")) AppColors.Error else AppColors.Warning,
            )
        }
        if (issues.size > MAX_ISSUES) {
            Text("…and ${issues.size - MAX_ISSUES} more (see logcat, tag AgentCatalog)", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
        }
    }
}

private const val MAX_ISSUES = 8

/** Made-up health and banking records for trying the Healthcare and Banking agents (debug builds only). */
@Composable
private fun SampleDataRow(
    hasSample: Boolean?,
    message: String?,
    busy: Boolean,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tag("DATA", if (hasSample == true) AppColors.Success else Color.Gray)
            Text(
                when (hasSample) {
                    true -> "Sample data is in your vault (fictional doctors, appointments, medications, allergies, bank accounts and transactions)."
                    false -> "No sample data (or only part of it). Add it to try the Healthcare and Banking agents."
                    null -> "Checking for sample data…"
                },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            when {
                busy -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                hasSample == true -> TextButton(onClick = onRemove) { Text("Remove") }
                else -> TextButton(onClick = onAdd) { Text("Add") }
            }
        }
        message?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Color.Gray) }
    }
}

@Composable
private fun RunCard(run: AgentLabViewModel.Run) {
    val r = run.route
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        border = BorderStroke(1.dp, AppColors.LightBorder),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("“${run.text}”", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Tag(r.industry, AppColors.BrandBlue)
                Tag(r.intent, AppColors.BrandText)
            }
            Text(
                buildString {
                    append("Decided by ").append(
                        when (r.source) {
                            RouteSource.RULES -> "the rules"
                            RouteSource.NANO -> "Gemini Nano"
                            RouteSource.RULES_FALLBACK -> "the rules (Nano couldn't help)"
                        },
                    )
                    append(" · ").append(r.millis).append(" ms")
                },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = if (r.source == RouteSource.NANO) AppColors.BrandBlue else AppColors.BrandText,
            )
            if (r.source != RouteSource.RULES) {
                Text("Rules alone said: ${r.rulesSaid}", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                r.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color.Gray) }
            }
            Text(
                buildString {
                    append("Confidence ").append(String.format(Locale.US, "%.0f%%", r.confidence * 100))
                    append(" · ").append(
                        when (r.readOnly) {
                            true -> "read-only (answered from the vault)"
                            false -> "outward action (needs approval, Phase 2+)"
                            null -> "no intent"
                        },
                    )
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (r.slots.isNotEmpty()) {
                Text("Slots: " + r.slots.entries.joinToString { "${it.key}=${it.value}" }, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                if (r.schemaValid) "Schema check: OK" else "Schema check: FAILED",
                style = MaterialTheme.typography.bodySmall,
                color = if (r.schemaValid) AppColors.Success else AppColors.Error,
            )
            if (run.updates.isNotEmpty()) {
                HorizontalDivider(color = AppColors.LightBorder)
                run.updates.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}

@Composable
private fun AuditRow(row: AiRequestLogEntity) {
    val color = when (row.ai_decision) {
        AiDecision.APPROVE -> AppColors.Success
        AiDecision.DENY -> AppColors.Error
        else -> AppColors.Warning
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Tag(row.ai_decision.name, color)
            Text("#${row.ai_request_id} · ${row.request_domain} · data: ${row.requested_data}", style = MaterialTheme.typography.bodySmall)
        }
        Text(row.decision_reason.orEmpty(), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        Text(row.created_at, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
    }
}

/** One workflow step: what ran and how it ended (never the data it read). */
@Composable
private fun StepRow(row: ExecutionLogEntity) {
    val color = when (row.status) {
        ExecutionStatus.OK -> AppColors.Success
        ExecutionStatus.DENIED, ExecutionStatus.FAILED -> AppColors.Error
        else -> AppColors.Warning
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Tag(row.status.name, color)
            Text("${row.workflow_code} #${row.step_no} ${row.step_type}", style = MaterialTheme.typography.bodySmall)
        }
        val detail = listOfNotNull(
            row.tool_code ?: row.prompt_code,
            row.record_count?.let { "$it records" },
            "${row.duration_ms} ms",
            row.error_code,
            row.router_source?.let { "router $it" },
            row.ai_request_id?.let { "audit #$it" },
        ).joinToString(" · ")
        Text(detail, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        Text("task ${row.task_id.take(8)} · ${row.created_at}", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
    }
}

@Composable
private fun Tag(text: String, color: Color) {
    Text(
        text = text,
        color = Color.White,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}
