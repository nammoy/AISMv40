package com.app.aisheildme.namtran.tier1_ui.feature.healthimport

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
import com.app.aisheildme.namtran.tier1_ui.feature.healthimport.HealthImportViewModel.Step
import com.app.aisheildme.namtran.tier2_vault.healthimport.HealthImportDraft
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Healthcare → Import health records. Opened after the vault is unlocked. */
@Composable
fun HealthImportScreen(
    onBack: () -> Unit,
    onAskAgent: () -> Unit,
    viewModel: HealthImportViewModel = hiltViewModel(),
) {
    val step by viewModel.step.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { viewModel.onFileChosen(it) }
    val choose = { picker.launch(arrayOf("application/json", "application/fhir+json", "application/x-ndjson", "application/xml", "text/xml", "application/zip", "text/plain", "*/*")) }

    Scaffold(
        topBar = { SimpleAppBar(title = "Import health records", onBack = onBack) },
        containerColor = AppColors.LightBackground,
        bottomBar = {
            (step as? Step.Review)?.let { review ->
                Box(Modifier.fillMaxWidth().background(AppColors.LightBackground).navigationBarsPadding().padding(16.dp)) {
                    Button(onClick = viewModel::save, enabled = review.keep.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                        Text(if (review.keep.isEmpty()) "Select records to save" else "Save ${review.keep.size} records to my vault")
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val s = step) {
                Step.Choose -> ChooseFile(onChoose = choose)
                Step.Reading -> Busy("Reading the file on this phone…")
                Step.Saving -> Busy("Saving to your encrypted vault…")
                is Step.Review -> Review(s, onToggle = viewModel::toggle, onSetAll = viewModel::setAll)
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
        Text("Bring your records from your doctor's office into your vault.", style = MaterialTheme.typography.titleMedium, color = AppColors.BrandText)
        Steps(
            "1. In your patient portal (for example MyChart), look for \"Download my record\", \"Share my record\" or \"Health summary\", and download the file. A .zip is fine.",
            "2. Tap Choose file and pick that file.",
            "3. Check what the app found and untick anything you don't want.",
            "4. Save. The Ask AI-ShieldMe chat can then answer from your records.",
        )
        PrivacyNote("The file is read on this phone. Nothing is uploaded, and only what you keep is saved, in your encrypted vault.")
        Text("Supported: health summaries (C-CDA .xml), FHIR (.json, .ndjson), and .zip downloads that contain them.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        Spacer(Modifier.height(8.dp))
        Button(onClick = onChoose, modifier = Modifier.fillMaxWidth()) { Text("Choose file") }
    }
}

@Composable
private fun Steps(vararg lines: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText) }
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

/** One reviewable item. */
private data class Item(val key: String, val title: String, val detail: String?)

@Composable
private fun Review(review: Step.Review, onToggle: (String) -> Unit, onSetAll: (List<String>, Boolean) -> Unit) {
    val d = review.draft
    val sections = sections(d)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppColors.LightSurface).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("Records for ${d.patient ?: "an unnamed patient"}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("From \"${review.fileName}\" (${d.format}). Make sure these are your records.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                if (d.skipped.isNotEmpty()) {
                    Text(
                        "Not imported in this version: " + d.skipped.entries.joinToString { "${it.value} ${it.key}" },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray,
                    )
                }
            }
        }
        sections.forEach { (title, items) ->
            if (items.isEmpty()) return@forEach
            item(key = "h-$title") {
                val keys = items.map { it.key }
                val allOn = keys.all { it in review.keep }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("$title (${items.size})", style = MaterialTheme.typography.titleSmall, color = AppColors.BrandText, modifier = Modifier.weight(1f))
                    TextButton(onClick = { onSetAll(keys, !allOn) }) { Text(if (allOn) "None" else "All") }
                }
            }
            items(items, key = { it.key }) { item ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AppColors.LightSurface)
                        .clickable { onToggle(item.key) }.padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = item.key in review.keep, onCheckedChange = { onToggle(item.key) })
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(item.title, style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText)
                        item.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color.Gray) }
                    }
                }
            }
        }
    }
}

private fun sections(d: HealthImportDraft): List<Pair<String, List<Item>>> {
    val doctorName = d.doctors.associate { it.key to "Dr. ${it.firstName} ${it.lastName}".replace("  ", " ") }
    return listOf(
        "Doctors" to d.doctors.map { Item(it.key, doctorName.getValue(it.key), listOfNotNull(it.specialty, it.organization, it.phone).joinToString(" · ").ifBlank { null }) },
        "Appointments and visits" to d.appointments.map {
            Item(it.key, listOfNotNull(it.reason, it.doctorKey?.let(doctorName::get)).joinToString(" with ").ifBlank { "Appointment" },
                "${local(it.startUtc)} · ${it.status.name.lowercase().replace('_', ' ')}")
        },
        "Medications" to d.medications.map { Item(it.key, listOfNotNull(it.name, it.dose).joinToString(" "), listOfNotNull(it.frequency, it.status.name.lowercase()).joinToString(" · ")) },
        "Allergies" to d.allergies.map { Item(it.key, it.allergen, listOfNotNull(it.severity?.name?.lowercase(), it.reaction).joinToString(", ").ifBlank { null }) },
        "Conditions" to d.conditions.map { Item(it.key, it.name, listOfNotNull(it.status.name.lowercase(), it.onsetDate?.let { d -> "since $d" }).joinToString(" · ")) },
        "Vital signs" to d.vitals.map { v -> Item(v.key, "${v.label}: ${v.valueText ?: v.valueNumeric?.let { n -> if (n % 1.0 == 0.0) n.toLong().toString() else n.toString() }.orEmpty()} ${v.unit.orEmpty()}".trim(), local(v.measuredUtc)) },
    )
}

private val LOCAL_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy 'at' h:mm a", Locale.US)

private fun local(vaultUtc: String): String = runCatching {
    LOCAL_FORMAT.format(LocalDateTime.parse(vaultUtc.replace(' ', 'T')).atZone(ZoneOffset.UTC).withZoneSameInstant(ZoneId.systemDefault()))
}.getOrDefault(vaultUtc)

@Composable
private fun Done(done: Step.Done, onAskAgent: () -> Unit, onAnother: () -> Unit, onClose: () -> Unit) {
    val r = done.result
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(24.dp))
        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = AppColors.Success, modifier = Modifier.size(56.dp))
        Text(if (r.added > 0) "Saved to your vault" else "Nothing new to save", style = MaterialTheme.typography.titleMedium, color = AppColors.BrandText)
        Text(r.toString().replaceFirstChar { it.uppercase() } + ".", style = MaterialTheme.typography.bodyMedium, color = AppColors.BrandText)
        if (r.alreadyInVault > 0) {
            Text("${r.alreadyInVault} were already in your vault and weren't added again.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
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
