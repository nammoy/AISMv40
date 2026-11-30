package com.app.aisheildme.namtran.tier1_ui.feature.agentlab

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestLogEntity
import com.app.aisheildme.namtran.tier2_vault.gateway.VaultGateway
import com.app.aisheildme.namtran.tier3_negotiator.NegotiatorFacade
import com.app.aisheildme.namtran.tier3_negotiator.TaskUpdate
import com.app.aisheildme.namtran.tier3_negotiator.UserInput
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CurrentUser
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentRouter
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Debug-only test bench for Tier 3 (see [AgentLabScreen]). For each sentence it shows what the
 * router decided, every update the orchestrator emitted, and the newest rows of the audit log, so
 * the work of Phase 1 can be tried on a phone before the agent chat screen exists.
 */
@HiltViewModel
class AgentLabViewModel @Inject constructor(
    private val router: IntentRouter,
    private val negotiator: NegotiatorFacade,
    private val vault: VaultGateway,
    private val currentUser: CurrentUser,
) : ViewModel() {

    /** What the router returned for one sentence, plus what the schema says about it. */
    data class RouteView(
        val industry: String,
        val intent: String,
        val confidence: Float,
        val slots: Map<String, String>,
        /** True: answered from the vault. False: an outward action that will need approval. Null: unknown. */
        val readOnly: Boolean?,
        val schemaValid: Boolean,
        val millis: Long,
    )

    data class Run(
        val id: Long,
        val text: String,
        val route: RouteView,
        val updates: List<String>,
    )

    data class UiState(
        val input: String = "",
        val running: Boolean = false,
        val runs: List<Run> = emptyList(),
        val audit: List<AiRequestLogEntity> = emptyList(),
        val signedIn: Boolean = true,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var nextId = 0L

    init {
        viewModelScope.launch { refreshAudit() }
    }

    fun onInputChange(text: String) = _state.update { it.copy(input = text) }

    fun useSample(text: String) {
        _state.update { it.copy(input = text) }
        send()
    }

    fun send() {
        val text = _state.value.input.trim()
        if (text.isEmpty() || _state.value.running) return
        val id = nextId++
        _state.update { it.copy(running = true) }

        viewModelScope.launch {
            try {
                val started = System.nanoTime()
                val route = router.route(text)
                val millis = (System.nanoTime() - started) / 1_000_000
                addOrReplace(Run(id, text, route.toView(millis), emptyList()))

                negotiator.submit(UserInput(text)).collect { update ->
                    _state.update { s ->
                        s.copy(runs = s.runs.map { if (it.id == id) it.copy(updates = it.updates + describe(update)) else it })
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.update { s ->
                    s.copy(runs = s.runs.map { if (it.id == id) it.copy(updates = it.updates + "Error: ${e.message}") else it })
                }
            } finally {
                refreshAudit()
                _state.update { it.copy(running = false, input = "") }
            }
        }
    }

    private fun addOrReplace(run: Run) = _state.update { s -> s.copy(runs = listOf(run) + s.runs.filterNot { it.id == run.id }) }

    private suspend fun refreshAudit() {
        val userId = currentUser.userId()
        if (userId == null) {
            _state.update { it.copy(signedIn = false, audit = emptyList()) }
            return
        }
        val rows = vault.decisions(userId).take(AUDIT_ROWS)
        _state.update { it.copy(signedIn = true, audit = rows) }
    }

    private fun Route.toView(millis: Long): RouteView {
        val spec = IntentSchema.find(industry, intent)
        return RouteView(
            industry = industry?.name ?: "—",
            intent = intent,
            confidence = confidence,
            slots = slots,
            readOnly = spec?.readOnly,
            schemaValid = IntentSchema.isValid(this),
            millis = millis,
        )
    }

    private fun describe(update: TaskUpdate): String = when (update) {
        is TaskUpdate.Progress -> "Progress: ${update.message}"
        is TaskUpdate.NeedsAnswer -> "Question: ${update.question}"
        is TaskUpdate.NeedsApproval -> "Needs approval: send ${update.request.categories} to ${update.request.recipient}"
        is TaskUpdate.Completed -> "Answer: ${update.answer}  [${update.provenance}]"
        is TaskUpdate.Failed -> "Failed: ${update.reason}"
        is TaskUpdate.Cancelled -> "Cancelled"
    }

    companion object {
        const val AUDIT_ROWS = 10

        val SAMPLES = listOf(
            "When is my next appointment with Dr. Patel?",
            "What medications am I on?",
            "Do I have any allergies?",
            "How much did I spend last month?",
            "What's my account balance?",
            "Dispute the charge from yesterday",
            "Where is my order?",
            "Can I still return my headphones?",
            "Is my physical therapy visit covered?",
            "What's the status of my claim?",
            "What's the weather tomorrow?",
        )
    }
}
