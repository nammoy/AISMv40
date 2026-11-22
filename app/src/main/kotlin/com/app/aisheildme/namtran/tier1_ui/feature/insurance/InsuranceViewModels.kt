package com.app.aisheildme.namtran.tier1_ui.feature.insurance

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.app.aisheildme.namtran.core.common.runCatchingApp
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceClaimEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceCoverageCategoryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceCoverageRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePolicySummary
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePolicyTypeEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsurancePremiumEntity
import com.app.aisheildme.namtran.tier2_vault.data.repository.InsuranceRepository
import com.app.aisheildme.namtran.tier2_vault.data.repository.NewInsuranceClaim
import com.app.aisheildme.namtran.tier2_vault.data.repository.NewInsuranceCoverage
import com.app.aisheildme.namtran.tier2_vault.data.repository.NewInsurancePolicy
import com.app.aisheildme.namtran.tier2_vault.data.repository.NewInsurancePremium
import com.app.aisheildme.namtran.tier1_ui.navigation.InsurancePolicyDetailRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

// ------------------------------------------------------------------ list

data class InsuranceListState(
    val isLoading: Boolean = true,
    val policies: List<InsurancePolicySummary> = emptyList(),
)

@HiltViewModel
class InsuranceViewModel @Inject constructor(
    repository: InsuranceRepository,
) : ViewModel() {
    val state: StateFlow<InsuranceListState> = repository.observePolicies()
        .map { InsuranceListState(isLoading = false, policies = it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InsuranceListState())
}

// ------------------------------------------------------------------ add policy

data class AddPolicyState(
    val form: NewInsurancePolicy = NewInsurancePolicy(),
    val policyTypes: List<InsurancePolicyTypeEntity> = emptyList(),
    val isSaving: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
class AddInsurancePolicyViewModel @Inject constructor(
    private val repository: InsuranceRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(AddPolicyState())
    val state: StateFlow<AddPolicyState> = _state.asStateFlow()

    private val _saved = Channel<Long>(Channel.BUFFERED)
    val saved = _saved.receiveAsFlow()

    init {
        viewModelScope.launch {
            val types = repository.policyTypes()
            val prefill = repository.profilePrefill()
            _state.update { it.copy(policyTypes = types, form = prefill) }
        }
    }

    fun update(transform: (NewInsurancePolicy) -> NewInsurancePolicy) =
        _state.update { it.copy(form = transform(it.form), error = null) }

    fun save() {
        if (_state.value.isSaving) return
        _state.update { it.copy(isSaving = true, error = null) }
        viewModelScope.launch {
            runCatchingApp { repository.createPolicy(_state.value.form) }
                .onSuccess { _saved.send(it) }
                .onFailure { e -> _state.update { it.copy(error = e.message) } }
            _state.update { it.copy(isSaving = false) }
        }
    }
}

// ------------------------------------------------------------------ policy detail

data class PolicyDetailState(
    val isLoading: Boolean = true,
    val policy: InsurancePolicySummary? = null,
    val coverage: List<InsuranceCoverageRow> = emptyList(),
    val premiums: List<InsurancePremiumEntity> = emptyList(),
    val claims: List<InsuranceClaimEntity> = emptyList(),
)

@HiltViewModel
class InsurancePolicyDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: InsuranceRepository,
) : ViewModel() {

    val policyId: Long = savedStateHandle.toRoute<InsurancePolicyDetailRoute>().policyId

    val state: StateFlow<PolicyDetailState> = combine(
        repository.observePolicy(policyId),
        repository.observeCoverage(policyId),
        repository.observePremiums(policyId),
        repository.observeClaims(policyId),
    ) { policy, coverage, premiums, claims ->
        PolicyDetailState(false, policy, coverage, premiums, claims)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PolicyDetailState())

    private val _categories = MutableStateFlow<List<InsuranceCoverageCategoryEntity>>(emptyList())
    val categories: StateFlow<List<InsuranceCoverageCategoryEntity>> = _categories.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private val _deleted = Channel<Unit>(Channel.CONFLATED)
    val deleted = _deleted.receiveAsFlow()

    init {
        viewModelScope.launch { _categories.value = repository.coverageCategories() }
    }

    /** Runs a write; returns true on success so the dialog can close, else posts the error. */
    private fun write(onDone: (Boolean) -> Unit = {}, block: suspend () -> Unit) {
        viewModelScope.launch {
            val result = runCatchingApp { block() }
            result.exceptionOrNull()?.let { _messages.send(friendly(it)) }
            onDone(result.isSuccess)
        }
    }

    fun addClaim(claim: NewInsuranceClaim, onDone: (Boolean) -> Unit) =
        write(onDone) { repository.addClaim(policyId, claim) }

    fun addPremium(premium: NewInsurancePremium, onDone: (Boolean) -> Unit) =
        write(onDone) { repository.addPremium(policyId, premium) }

    fun addCoverage(coverage: NewInsuranceCoverage, onDone: (Boolean) -> Unit) =
        write(onDone) { repository.addCoverage(policyId, coverage) }

    fun togglePremiumPaid(premium: InsurancePremiumEntity) =
        write { repository.setPremiumPaid(premium, premium.payment_status.name != "PAID") }

    fun deleteClaim(id: Long) = write { repository.deleteClaim(id) }
    fun deletePremium(id: Long) = write { repository.deletePremium(id) }
    fun deleteCoverage(id: Long) = write { repository.deleteCoverage(id) }

    fun deletePolicy() = write { repository.deletePolicy(policyId); _deleted.send(Unit) }

    private fun friendly(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
            "UNIQUE constraint failed" in msg -> "That entry already exists for this policy."
            else -> msg.ifEmpty { "Something went wrong. Please try again." }
        }
    }
}
