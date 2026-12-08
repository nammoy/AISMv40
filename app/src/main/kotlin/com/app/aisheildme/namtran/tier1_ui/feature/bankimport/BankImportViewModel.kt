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
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ImportTargetRow
import com.app.aisheildme.namtran.tier2_vault.data.repository.VaultUserRepository
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboFileImporter
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboImportDraft
import com.app.aisheildme.namtran.tier2_vault.qboimport.QboReportKind
import com.app.aisheildme.namtran.tier4_vendor.qbo.QboReportReader
import com.app.aisheildme.namtran.tier3_negotiator.fileimport.CsvLayoutAdvisor
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvAccount
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFile
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFileReader
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvLayout
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvLayoutStore
import com.app.aisheildme.namtran.tier4_vendor.ofx.BankFileException
import com.app.aisheildme.namtran.tier4_vendor.ofx.OfxFileReader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Import accounts and transactions from a file the user downloaded from their bank's website
 * (OFX, QFX or QBO, or a CSV, from any bank): read it on the phone, show what it contains, and save
 * only the accounts the user keeps. No bank password is involved and nothing is uploaded anywhere.
 *
 * A CSV names no account and every bank lays it out differently, so it first goes through [Step.Columns]:
 * the guessed (or remembered) columns and the account it belongs to. The layout is remembered once saved.
 */
@HiltViewModel
class BankImportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: BankFileImporter,
    private val users: VaultUserRepository,
    private val layouts: CsvLayoutStore,
    private val advisor: CsvLayoutAdvisor,
    private val qbo: QboFileImporter,
) : ViewModel() {

    /** Which account a CSV goes into: one already in the vault, or a new one the user describes. */
    sealed interface Target {
        data class Existing(val row: ImportTargetRow) : Target
        data object New : Target
    }

    /** Where the Columns step's layout came from. */
    enum class LayoutSource {
        /** Confirmed before for a file with the same header. */
        REMEMBERED,
        /** Suggested by Gemini Nano from the header and sample rows, checked against every row. */
        AI,
        /** The usual column names and value patterns. */
        RULES,
    }

    sealed interface Step {
        data object Choose : Step
        data class Reading(val message: String = "Reading the file on this phone…") : Step
        data class Columns(
            val file: CsvBankFile,
            val layout: CsvLayout,
            /** Where [layout] came from (it may since have been changed by the user). */
            val source: LayoutSource,
            /** Why on-device AI's suggestion wasn't used, when it wasn't (shown small). */
            val sourceNote: String? = null,
            val targets: List<ImportTargetRow>,
            val target: Target?,
            val newType: BankAccountType = BankAccountType.CHECKING,
            val newLast4: String = "",
            val newBank: String = "",
            val balanceText: String = "",
        ) : Step {
            val reading: CsvBankFile.Reading by lazy { file.read(layout) }
            val newLast4Valid: Boolean get() = newLast4.length == 4 && newLast4.all { it.isLetterOrDigit() }
            val balance: Double? get() = balanceText.replace(",", "").replace("$", "").trim().toDoubleOrNull()
            val balanceValid: Boolean get() = balanceText.isBlank() || balance != null
            /** Most descriptions have letters; a Description column of numbers is almost surely the amount or a date picked by mistake. */
            val descriptionIsText: Boolean get() = reading.transactions.let { ts ->
                ts.isEmpty() || ts.count { t -> t.merchant.orEmpty().any(Char::isLetter) } * 2 >= ts.size
            }
            val ready: Boolean get() = layout.isComplete && reading.transactions.isNotEmpty() && descriptionIsText && balanceValid && when (target) {
                is Target.Existing -> true
                Target.New -> newLast4Valid && newBank.isNotBlank()
                null -> false
            }
            /** The type of the account the file goes into (decides how a balance is entered). */
            val accountType: BankAccountType? get() = when (target) {
                is Target.Existing -> target.row.account_type
                Target.New -> newType
                null -> null
            }
        }
        data class Review(
            val fileName: String,
            val draft: BankImportDraft,
            val keep: Set<String>,
            val bankName: String,
            /** New by ID but like a transaction already in the vault; saved only if ticked ([confirmed]). */
            val duplicates: List<PossibleDuplicate> = emptyList(),
            val confirmed: Set<TransactionKey> = emptySet(),
            /** For a CSV: the columns step it came from, to go back to and to remember its layout on save. */
            val columns: Columns? = null,
        ) : Step {
            /** The possible duplicates of the accounts being saved. */
            val shownDuplicates: List<PossibleDuplicate> get() = duplicates.filter { it.key.accountKey in keep }
        }
        data object Saving : Step
        data class Done(val result: BankFileImporter.Result, val bankName: String) : Step

        /** A QuickBooks Online report export: which company it is, and what saving it adds. */
        data class QboReview(
            val fileName: String,
            val draft: QboImportDraft,
            val companyName: String,
            /** QuickBooks companies already in the vault. */
            val companies: List<String>,
            /** What saving adds; null while it's worked out (or with no company name). */
            val preview: QboFileImporter.Preview?,
        ) : Step
        data class QboDone(val result: QboFileImporter.Result, val companyName: String, val kind: QboReportKind) : Step
        data class Problem(val message: String) : Step
    }

    private val _step = MutableStateFlow<Step>(Step.Choose)
    val step: StateFlow<Step> = _step.asStateFlow()

    fun onFileChosen(uri: Uri?) {
        if (uri == null) return
        _step.value = Step.Reading()
        viewModelScope.launch {
            _step.value = try {
                val (name, bytes) = withContext(Dispatchers.IO) { readBytes(uri) }
                if (isOfx(bytes)) {
                    val draft = withContext(Dispatchers.Default) { OfxFileReader().read(bytes, name) }
                    review(name, draft, draft.institution.orEmpty())
                } else {
                    val rows = withContext(Dispatchers.Default) { CsvBankFileReader().rows(bytes, name) }
                    val reports = QboReportReader()
                    if (reports.detect(rows) != null) {
                        qboReview(name, withContext(Dispatchers.Default) { reports.read(rows, name) })
                    } else {
                        columns(withContext(Dispatchers.Default) { CsvBankFileReader().open(rows, name, requireGuess = false) })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BankFileException) {
                Step.Problem(e.message ?: "This file couldn't be read.")
            } catch (e: Exception) {
                Step.Problem("This file couldn't be read: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    // ---- QuickBooks Online report ----

    private suspend fun qboReview(fileName: String, draft: QboImportDraft): Step.QboReview {
        val userId = users.currentUserId()
        val companies = userId?.let { qbo.companies(it) }.orEmpty().map { it.company_name }
        // One company already in the vault and the file names none (or the same): that one.
        val name = draft.companyName?.trim().orEmpty().ifEmpty { companies.singleOrNull().orEmpty() }
        val preview = userId?.takeIf { name.isNotBlank() }?.let { qbo.preview(it, name, draft) }
        return Step.QboReview(fileName, draft, name, companies, preview)
    }

    private var previewJob: Job? = null

    fun onCompanyNameChange(text: String) {
        val r = _step.value as? Step.QboReview ?: return
        val name = text.take(120)
        _step.value = r.copy(companyName = name, preview = null)
        previewJob?.cancel()
        if (name.isBlank()) return
        previewJob = viewModelScope.launch {
            val userId = users.currentUserId() ?: return@launch
            val preview = qbo.preview(userId, name.trim(), r.draft)
            _step.update { s -> if (s is Step.QboReview && s.companyName == name) s.copy(preview = preview) else s }
        }
    }

    fun saveQbo() {
        val r = _step.value as? Step.QboReview ?: return
        if (r.companyName.isBlank()) return
        _step.value = Step.Saving
        viewModelScope.launch {
            _step.value = try {
                val userId = users.currentUserId() ?: throw IllegalStateException("Please sign in first.")
                val result = qbo.import(userId, r.draft, r.companyName.trim())
                Step.QboDone(result, r.companyName.trim(), r.draft.kind)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Step.Problem("Nothing was saved: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /**
     * The layout for the Columns step: the one confirmed before for this header, else on-device AI's
     * suggestion (checked against every row), else the rules' guess. Nano isn't asked for a known header.
     */
    private suspend fun columns(file: CsvBankFile): Step.Columns {
        val remembered = layouts.find(file.signature)?.takeIf { it.fits(file.columnCount) && file.read(it).transactions.isNotEmpty() }
        val (layout, source, note) = if (remembered != null) {
            Triple(remembered, LayoutSource.REMEMBERED, null)
        } else {
            _step.value = Step.Reading("Working out the columns with on-device AI…")
            val s = advisor.suggest(file)
            val layout = s.layout ?: throw BankFileException(CsvBankFileReader.noColumnsMessage(file.fileName))
            Triple(layout, if (s.source == CsvLayoutAdvisor.Source.AI) LayoutSource.AI else LayoutSource.RULES, s.note)
        }
        val targets = users.currentUserId()?.let { importer.importTargets(it) }.orEmpty()
        // A card export that names the card: pick the vault account with those last 4.
        val hint = file.numberHint(layout)
        val match = hint?.let { h -> targets.filter { it.masked_account_number.endsWith(h) }.singleOrNull() }
        return Step.Columns(
            file = file, layout = layout, source = source, sourceNote = note, targets = targets,
            target = match?.let { Target.Existing(it) } ?: if (targets.isEmpty()) Target.New else null,
            newLast4 = hint.orEmpty(),
            newBank = CsvBankFileReader.institutionFromFileName(file.fileName).orEmpty(),
        )
    }

    private suspend fun review(fileName: String, draft: BankImportDraft, bankName: String, columns: Step.Columns? = null): Step.Review {
        val duplicates = users.currentUserId()?.let { importer.possibleDuplicates(it, draft) }.orEmpty()
        return Step.Review(fileName, draft, keep = draft.accountKeys.toSet(), bankName = bankName, duplicates = duplicates, columns = columns)
    }

    // ---- Columns step (CSV) ----

    fun onLayoutChange(layout: CsvLayout) = updateColumns { it.copy(layout = layout) }
    fun onTargetChange(target: Target) = updateColumns { it.copy(target = target) }
    fun onNewTypeChange(type: BankAccountType) = updateColumns { it.copy(newType = type) }
    fun onNewLast4Change(text: String) = updateColumns { it.copy(newLast4 = text.filter { c -> c.isLetterOrDigit() }.take(4)) }
    fun onNewBankChange(text: String) = updateColumns { it.copy(newBank = text.take(80)) }
    fun onBalanceChange(text: String) = updateColumns { it.copy(balanceText = text.take(20)) }

    private fun updateColumns(change: (Step.Columns) -> Step.Columns) = _step.update { s -> if (s is Step.Columns) change(s) else s }

    /** Columns confirmed: read the file into a draft for the usual review screen. */
    fun confirmColumns() {
        val c = _step.value as? Step.Columns ?: return
        if (!c.ready) return
        _step.value = Step.Reading()
        viewModelScope.launch {
            _step.value = try {
                val (account, bank) = when (val t = c.target) {
                    is Target.Existing -> CsvAccount(
                        type = t.row.account_type, last4 = t.row.masked_account_number.takeLast(4), currency = t.row.currency_code,
                    ) to t.row.institution
                    else -> CsvAccount(type = c.newType, last4 = c.newLast4.uppercase()) to c.newBank.trim()
                }
                // A card's balance is typed as what is owed; the vault keeps it negative.
                val typed = c.balance?.let { if (account.type == BankAccountType.CREDIT_CARD || account.type == BankAccountType.LOAN) -kotlin.math.abs(it) else it }
                val draft = withContext(Dispatchers.Default) { c.file.toDraft(c.layout, account.copy(balance = typed)) }
                review(c.file.fileName, draft, bank, columns = c)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BankFileException) {
                Step.Problem(e.message ?: "This file couldn't be read.")
            } catch (e: Exception) {
                Step.Problem("This file couldn't be read: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** From the review of a CSV back to its columns. */
    fun backToColumns() = _step.update { s -> (s as? Step.Review)?.columns ?: s }

    // ---- Review step ----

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
                val unticked = review.duplicates.filter { it.key !in review.confirmed }
                val skip = unticked.mapTo(HashSet()) { it.key }
                // Left unticked = the same transaction as the vault's copy, which takes the file's details.
                val sameAs = unticked.associate { it.key to it.existingId }
                val result = importer.import(userId, review.draft, review.keep, review.bankName.trim(), skip, sameAs)
                // Confirmed once: the next file with this bank's layout skips the guessing.
                review.columns?.let { runCatching { layouts.save(it.file.signature, it.layout) } }
                Step.Done(result, review.bankName.trim())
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

    /** An OFX file (.ofx, .qfx, .qbo) has an <OFX> element near the top, after its headers. */
    private fun isOfx(bytes: ByteArray): Boolean =
        String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1).contains("<OFX", ignoreCase = true)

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
