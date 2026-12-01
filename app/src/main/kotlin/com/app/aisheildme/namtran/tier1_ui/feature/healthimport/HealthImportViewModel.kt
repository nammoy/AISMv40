package com.app.aisheildme.namtran.tier1_ui.feature.healthimport

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.app.aisheildme.namtran.tier2_vault.data.repository.VaultUserRepository
import com.app.aisheildme.namtran.tier2_vault.healthimport.HealthImportDraft
import com.app.aisheildme.namtran.tier2_vault.healthimport.HealthRecordImporter
import com.app.aisheildme.namtran.tier4_vendor.fhir.FhirFileException
import com.app.aisheildme.namtran.tier4_vendor.fhir.FhirFileReader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Import health records from a file the user downloaded from their patient portal: read it on the
 * phone, show what it contains, and save only what the user keeps. Nothing is uploaded anywhere.
 */
@HiltViewModel
class HealthImportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: HealthRecordImporter,
    private val users: VaultUserRepository,
) : ViewModel() {

    sealed interface Step {
        data object Choose : Step
        data object Reading : Step
        data class Review(val fileName: String, val draft: HealthImportDraft, val keep: Set<String>) : Step
        data object Saving : Step
        data class Done(val result: HealthRecordImporter.Result) : Step
        data class Problem(val message: String) : Step
    }

    private val _step = MutableStateFlow<Step>(Step.Choose)
    val step: StateFlow<Step> = _step.asStateFlow()

    fun onFileChosen(uri: Uri?) {
        if (uri == null) return
        _step.value = Step.Reading
        viewModelScope.launch {
            _step.value = try {
                val (name, text) = withContext(Dispatchers.IO) { readText(uri) }
                val draft = withContext(Dispatchers.Default) { FhirFileReader().read(text) }
                if (draft.isEmpty) {
                    Step.Problem("No doctors, appointments, medications, allergies or conditions were found in \"$name\".")
                } else {
                    Step.Review(name, draft, keep = draft.itemKeys.toSet())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: FhirFileException) {
                Step.Problem(e.message ?: "This file couldn't be read.")
            } catch (e: Exception) {
                Step.Problem("This file couldn't be read: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun toggle(key: String) = _step.update { s ->
        if (s is Step.Review) s.copy(keep = if (key in s.keep) s.keep - key else s.keep + key) else s
    }

    fun setAll(keys: List<String>, on: Boolean) = _step.update { s ->
        if (s is Step.Review) s.copy(keep = if (on) s.keep + keys else s.keep - keys.toSet()) else s
    }

    fun save() {
        val review = _step.value as? Step.Review ?: return
        if (review.keep.isEmpty()) return
        _step.value = Step.Saving
        viewModelScope.launch {
            _step.value = try {
                val userId = users.currentUserId() ?: throw IllegalStateException("Please sign in first.")
                Step.Done(importer.import(userId, review.draft, review.keep))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Step.Problem("Nothing was saved: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun startOver() {
        _step.value = Step.Choose
    }

    private fun readText(uri: Uri): Pair<String, String> {
        var name = "the file"
        var size = -1L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        if (size > MAX_BYTES) throw FhirFileException("\"$name\" is larger than ${MAX_BYTES / 1_000_000} MB. Export a smaller date range from your patient portal.")
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw FhirFileException("\"$name\" couldn't be opened.")
        if (bytes.size > MAX_BYTES) throw FhirFileException("\"$name\" is larger than ${MAX_BYTES / 1_000_000} MB.")
        if (bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            throw FhirFileException("\"$name\" is a ZIP file. Unzip it first, then choose the .json file inside.")
        }
        return name to bytes.toString(Charsets.UTF_8)
    }

    private companion object {
        const val MAX_BYTES = 25_000_000L
    }
}
