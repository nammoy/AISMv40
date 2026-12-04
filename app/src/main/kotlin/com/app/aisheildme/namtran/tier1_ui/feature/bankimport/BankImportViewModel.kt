package com.app.aisheildme.namtran.tier1_ui.feature.bankimport

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.app.aisheildme.namtran.tier2_vault.bankimport.BankFileImporter
import com.app.aisheildme.namtran.tier2_vault.bankimport.BankImportDraft
import com.app.aisheildme.namtran.tier2_vault.bankimport.PossibleDuplicate
import com.app.aisheildme.namtran.tier2_vault.bankimport.TransactionKey
import com.app.aisheildme.namtran.tier2_vault.data.repository.VaultUserRepository
import com.app.aisheildme.namtran.tier4_vendor.ofx.BankFileException
import com.app.aisheildme.namtran.tier4_vendor.ofx.OfxFileReader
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
 * Import accounts and transactions from a file the user downloaded from their bank's website
 * (OFX, QFX or QBO, from any bank): read it on the phone, show what it contains, and save only the
 * accounts the user keeps. No bank password is involved and nothing is uploaded anywhere.
 */
@HiltViewModel
class BankImportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: BankFileImporter,
    private val users: VaultUserRepository,
) : ViewModel() {

    sealed interface Step {
        data object Choose : Step
        data object Reading : Step
        data class Review(
            val fileName: String,
            val draft: BankImportDraft,
            val keep: Set<String>,
            val bankName: String,
            /** New by ID but like a transaction already in the vault; saved only if ticked ([confirmed]). */
            val duplicates: List<PossibleDuplicate> = emptyList(),
            val confirmed: Set<TransactionKey> = emptySet(),
        ) : Step {
            /** The possible duplicates of the accounts being saved. */
            val shownDuplicates: List<PossibleDuplicate> get() = duplicates.filter { it.key.accountKey in keep }
        }
        data object Saving : Step
        data class Done(val result: BankFileImporter.Result, val bankName: String) : Step
        data class Problem(val message: String) : Step
    }

    private val _step = MutableStateFlow<Step>(Step.Choose)
    val step: StateFlow<Step> = _step.asStateFlow()

    fun onFileChosen(uri: Uri?) {
        if (uri == null) return
        _step.value = Step.Reading
        viewModelScope.launch {
            _step.value = try {
                val (name, bytes) = withContext(Dispatchers.IO) { readBytes(uri) }
                val draft = withContext(Dispatchers.Default) { OfxFileReader().read(bytes, name) }
                val duplicates = users.currentUserId()?.let { importer.possibleDuplicates(it, draft) }.orEmpty()
                Step.Review(name, draft, keep = draft.accountKeys.toSet(), bankName = draft.institution.orEmpty(), duplicates = duplicates)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BankFileException) {
                Step.Problem(e.message ?: "This file couldn't be read.")
            } catch (e: Exception) {
                Step.Problem("This file couldn't be read: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun toggle(key: String) = _step.update { s ->
        if (s is Step.Review) s.copy(keep = if (key in s.keep) s.keep - key else s.keep + key) else s
    }

    /** Ticks or unticks "save it anyway" on a possible duplicate. */
    fun toggleDuplicate(key: TransactionKey) = _step.update { s ->
        if (s is Step.Review) s.copy(confirmed = if (key in s.confirmed) s.confirmed - key else s.confirmed + key) else s
    }

    fun onBankNameChange(name: String) = _step.update { s -> if (s is Step.Review) s.copy(bankName = name.take(80)) else s }

    fun save() {
        val review = _step.value as? Step.Review ?: return
        if (review.keep.isEmpty() || review.bankName.isBlank()) return
        _step.value = Step.Saving
        viewModelScope.launch {
            _step.value = try {
                val userId = users.currentUserId() ?: throw IllegalStateException("Please sign in first.")
                val skip = review.duplicates.mapTo(HashSet()) { it.key } - review.confirmed
                Step.Done(importer.import(userId, review.draft, review.keep, review.bankName.trim(), skip), review.bankName.trim())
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

    private fun readBytes(uri: Uri): Pair<String, ByteArray> {
        var name = "the file"
        var size = -1L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        if (size > MAX_BYTES) throw BankFileException("\"$name\" is larger than ${MAX_BYTES / 1_000_000} MB. Download a shorter date range from your bank.")
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw BankFileException("\"$name\" couldn't be opened.")
        if (bytes.size > MAX_BYTES) throw BankFileException("\"$name\" is larger than ${MAX_BYTES / 1_000_000} MB.")
        return name to bytes
    }

    private companion object {
        const val MAX_BYTES = 25_000_000L
    }
}
