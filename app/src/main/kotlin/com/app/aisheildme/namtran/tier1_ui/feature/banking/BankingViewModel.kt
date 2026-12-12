package com.app.aisheildme.namtran.tier1_ui.feature.banking

import com.app.aisheildme.namtran.tier3_negotiator.agents.banking.FinancialClassificationAgent
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.RuleScope
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.app.aisheildme.namtran.tier1_ui.feature.bankimport.BankFileIds
import com.app.aisheildme.namtran.tier1_ui.navigation.BankAccountRoute
import com.app.aisheildme.namtran.tier2_vault.bankimport.BankFileImporter
import com.app.aisheildme.namtran.tier2_vault.bankimport.SpendingChoice
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountUse
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CommerceDao
import com.app.aisheildme.namtran.tier2_vault.data.repository.VaultUserRepository
import com.app.aisheildme.namtran.tier4_vendor.ofx.BankFileException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** What a vault list screen shows. */
sealed interface VaultList<out T> {
    data object Loading : VaultList<Nothing>
    data class Ready<T>(val items: List<T>) : VaultList<T>
    data class Problem(val message: String) : VaultList<Nothing>
}

/**
 * Banking: the accounts in the vault (imported from bank files, or the Agent Lab samples) with bank
 * and balance. Opened after the vault is unlocked; read again each time the screen shows, so an
 * import appears on return.
 */
@HiltViewModel
class BankingViewModel @Inject constructor(
    private val commerce: CommerceDao,
    private val users: VaultUserRepository,
) : ViewModel() {

    private val _accounts = MutableStateFlow<VaultList<BankAccountRow>>(VaultList.Loading)
    val accounts: StateFlow<VaultList<BankAccountRow>> = _accounts.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            _accounts.value = load {
                val userId = users.currentUserId() ?: return@load VaultList.Problem("Please sign in first.")
                VaultList.Ready(commerce.bankAccounts(userId))
            }
        }
    }
}

/**
 * Undoing a file import into this account: the user picks the same file again, the phone works out
 * the transaction IDs it gave, shows what would go, and removes them only after a yes.
 */
sealed interface FileRemoval {
    data object Idle : FileRemoval
    data object Reading : FileRemoval
    data class Confirm(val fileName: String, val ids: List<String>, val removal: BankFileImporter.Removal) : FileRemoval
    data class Message(val title: String, val text: String) : FileRemoval
}

/** A tapped transaction to mark personal or business; [others] more of the user's share its payee. */
data class PurposeEdit(val transaction: BankTransactionRow, val others: Int)

/** One account's latest transactions. */
@HiltViewModel
class BankAccountViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val commerce: CommerceDao,
    private val users: VaultUserRepository,
    private val importer: BankFileImporter,
    private val classifier: FinancialClassificationAgent,
    private val fileIds: BankFileIds,
) : ViewModel() {

    val route: BankAccountRoute = savedStateHandle.toRoute()

    private val _transactions = MutableStateFlow<VaultList<BankTransactionRow>>(VaultList.Loading)
    val transactions: StateFlow<VaultList<BankTransactionRow>> = _transactions.asStateFlow()

    private val _removal = MutableStateFlow<FileRemoval>(FileRemoval.Idle)
    val removal: StateFlow<FileRemoval> = _removal.asStateFlow()

    /** True once the account was deleted (the screen goes back). */
    private val _deleted = MutableStateFlow(false)
    val deleted: StateFlow<Boolean> = _deleted.asStateFlow()

    /** Deletes the account and all its transactions; asked for after a confirmation. */
    fun deleteAccount() {
        viewModelScope.launch {
            try {
                val userId = users.currentUserId() ?: throw BankFileException("Please sign in first.")
                if (importer.deleteAccount(userId, route.accountId) != null) _deleted.value = true
                else _removal.value = FileRemoval.Message("Nothing was deleted", "This account isn't in your vault any more.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _removal.value = FileRemoval.Message("Nothing was deleted", e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** The account itself (for its personal / business label); null until read. */
    private val _account = MutableStateFlow<BankAccountRow?>(null)
    val account: StateFlow<BankAccountRow?> = _account.asStateFlow()

    init {
        reload()
    }

    private fun reload() {
        viewModelScope.launch {
            _transactions.value = load {
                val userId = users.currentUserId() ?: return@load VaultList.Problem("Please sign in first.")
                _account.value = commerce.bankAccounts(userId).firstOrNull { it.bank_account_id == route.accountId }
                VaultList.Ready(commerce.accountTransactions(userId, route.accountId, LIMIT))
            }
        }
    }

    /**
     * Marks the account as a business account (with the business's name, blank for none) or back to
     * personal, and reclassifies its transactions: on a business account every purchase is a business
     * expense unless marked otherwise there. Going back to personal, Nano suggests again afterwards.
     */
    fun setUse(use: BankAccountUse, businessName: String? = null) {
        viewModelScope.launch {
            runCatching {
                val userId = users.currentUserId() ?: return@launch
                if (!classifier.setAccountUse(userId, route.accountId, use, businessName)) return@launch
                reload() // the transactions' "· business" tags follow the account's label
                if (use == BankAccountUse.PERSONAL) {
                    classifier.classify(userId) // Nano's suggestions for the purchases that are open again
                    reload()
                }
            }
        }
    }

    /** The transaction being marked personal or business, with how many others share its payee. */
    private val _purposeEdit = MutableStateFlow<PurposeEdit?>(null)
    val purposeEdit: StateFlow<PurposeEdit?> = _purposeEdit.asStateFlow()

    fun onTransactionTapped(t: BankTransactionRow) {
        viewModelScope.launch {
            runCatching {
                val userId = users.currentUserId() ?: return@launch
                _purposeEdit.value = PurposeEdit(t, others = importer.payeeCount(userId, t.payee) - 1)
            }
        }
    }

    /** Marks the tapped transaction [choice], and with [samePayee] every other one from its payee. */
    fun classify(choice: SpendingChoice, samePayee: Boolean) {
        val edit = _purposeEdit.value ?: return
        _purposeEdit.value = null
        viewModelScope.launch {
            runCatching {
                val userId = users.currentUserId() ?: return@launch
                classifier.choose(userId, edit.transaction.banking_transaction_id, choice.categoryId, if (samePayee) RuleScope.PAYEE else RuleScope.TRANSACTION)
                reload()
            }
        }
    }

    fun dismissPurpose() {
        _purposeEdit.value = null
    }

    /** The file the user picked to take out of this account; null when the picker was cancelled. */
    fun onRemoveFileChosen(uri: Uri?) {
        if (uri == null) return
        _removal.value = FileRemoval.Reading
        viewModelScope.launch {
            _removal.value = try {
                val userId = users.currentUserId() ?: throw BankFileException("Please sign in first.")
                val masked = importer.maskedNumberOf(userId, route.accountId)
                    ?: throw BankFileException("This account isn't in your vault any more.")
                val (name, ids) = withContext(Dispatchers.IO) { fileIds.read(uri, masked) }
                val preview = importer.removalPreview(userId, route.accountId, ids)
                if (preview.found == 0 && preview.shared > 0) {
                    // Everything it had, another imported file has too: nothing goes; the rows become that file's.
                    importer.removeFileTransactions(userId, route.accountId, ids)
                    reload()
                    FileRemoval.Message(
                        "Nothing to remove",
                        "All ${preview.shared} of this account's transactions from \"$name\" are also in another file you imported, so they stay.",
                    )
                } else if (preview.found == 0) {
                    FileRemoval.Message(
                        "Nothing to remove",
                        "None of the ${preview.inFile} transactions in \"$name\" are in this account.",
                    )
                } else {
                    FileRemoval.Confirm(name, ids, preview)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BankFileException) {
                FileRemoval.Message("Couldn't read the file", e.message ?: "The file couldn't be read.")
            } catch (e: Exception) {
                FileRemoval.Message("Couldn't read the file", e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun confirmRemoval() {
        val confirm = _removal.value as? FileRemoval.Confirm ?: return
        _removal.value = FileRemoval.Reading
        viewModelScope.launch {
            _removal.value = try {
                val userId = users.currentUserId() ?: throw BankFileException("Please sign in first.")
                val done = importer.removeFileTransactions(userId, route.accountId, confirm.ids)
                runCatching { classifier.classify(userId, useModel = false) } // recurring payments and merchants without those rows
                reload()
                FileRemoval.Message(
                    "Removed",
                    "${done.found} transaction${if (done.found == 1) "" else "s"} from \"${confirm.fileName}\" " +
                        "removed from this account." +
                        if (done.balanceKept) " The balance wasn't changed." else "",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileRemoval.Message("Nothing was removed", e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun dismissRemoval() {
        _removal.value = FileRemoval.Idle
    }

    companion object {
        const val LIMIT = 200
    }
}

private suspend fun <T> load(block: suspend () -> VaultList<T>): VaultList<T> =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        VaultList.Problem("Your vault couldn't be read: ${e.message ?: e.javaClass.simpleName}")
    }
