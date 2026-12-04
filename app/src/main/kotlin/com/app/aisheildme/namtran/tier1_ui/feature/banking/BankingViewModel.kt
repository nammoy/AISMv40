package com.app.aisheildme.namtran.tier1_ui.feature.banking

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.app.aisheildme.namtran.tier1_ui.navigation.BankAccountRoute
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CommerceDao
import com.app.aisheildme.namtran.tier2_vault.data.repository.VaultUserRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

/** One account's latest transactions. */
@HiltViewModel
class BankAccountViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val commerce: CommerceDao,
    private val users: VaultUserRepository,
) : ViewModel() {

    val route: BankAccountRoute = savedStateHandle.toRoute()

    private val _transactions = MutableStateFlow<VaultList<BankTransactionRow>>(VaultList.Loading)
    val transactions: StateFlow<VaultList<BankTransactionRow>> = _transactions.asStateFlow()

    init {
        viewModelScope.launch {
            _transactions.value = load {
                val userId = users.currentUserId() ?: return@load VaultList.Problem("Please sign in first.")
                VaultList.Ready(commerce.accountTransactions(userId, route.accountId, LIMIT))
            }
        }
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
