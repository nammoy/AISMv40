package com.app.aisheildme.namtran.tier1_ui.feature.agentlab

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAi
import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAiStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ExecutionLogEntity
import com.app.aisheildme.namtran.tier2_vault.gateway.ConversationVault
import com.app.aisheildme.namtran.tier2_vault.dev.BankingSampleData
import com.app.aisheildme.namtran.tier2_vault.dev.HealthSampleData
import com.app.aisheildme.namtran.tier2_vault.gateway.VaultGateway
import com.app.aisheildme.namtran.tier3_negotiator.NegotiatorFacade
import com.app.aisheildme.namtran.tier3_negotiator.TaskUpdate
import com.app.aisheildme.namtran.tier3_negotiator.UserInput
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalogProvider
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogIssue
import com.app.aisheildme.namtran.tier3_negotiator.config.LoadedCatalog
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AgentConfigSeeder
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CurrentUser
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentRouter
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchemaSource
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.RouteSource
import com.app.aisheildme.namtran.tier3_negotiator.router.RuleRouter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Debug-only test bench for Tier 3 (see [AgentLabScreen]). For each sentence it shows what the
 * app's router decided (and who decided: the rules or Gemini Nano), what the rules alone would
 * have said, every update the orchestrator emitted, and the newest rows of the audit log.
 */
@HiltViewModel
class AgentLabViewModel @Inject constructor(
    private val router: IntentRouter,
    private val rules: RuleRouter,
    private val negotiator: NegotiatorFacade,
    private val vault: VaultGateway,
    private val currentUser: CurrentUser,
    private val ai: OnDeviceAi,
    private val sampleData: HealthSampleData,
    private val bankingSample: BankingSampleData,
    private val catalogs: AgentCatalogProvider,
    private val schemas: IntentSchemaSource,
    private val conversations: ConversationVault,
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
        val source: RouteSource,
        val note: String?,
        /** The rule router's own answer, for comparison. */
        val rulesSaid: String,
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
        /** Newest workflow steps from the execution log (what ran, never data values). */
        val steps: List<ExecutionLogEntity> = emptyList(),
        val signedIn: Boolean = true,
        val nanoStatus: OnDeviceAiStatus? = null,
        val nanoDetail: String = "Checking Gemini Nano…",
        val downloading: Boolean = false,
        /** Null while unknown. */
        val hasSampleData: Boolean? = null,
        val sampleMessage: String? = null,
        val sampleBusy: Boolean = false,
        /** Agent framework configuration (Phase 2): a one-line summary and any problems found. */
        val catalogSummary: String = "Loading agent configuration…",
        val catalogIssues: List<String> = emptyList(),
        /** Null while loading; false when there is at least one error. */
        val catalogOk: Boolean? = null,
        val catalogBusy: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var nextId = 0L

    init {
        viewModelScope.launch { refreshAudit() }
        viewModelScope.launch { refreshNano() }
        viewModelScope.launch { refreshSample() }
        viewModelScope.launch { showCatalog(catalogs.get()) }
    }

    /** Checks the seed files again and rebuilds the configuration database if they changed. */
    fun reloadCatalog() {
        if (_state.value.catalogBusy) return
        _state.update { it.copy(catalogBusy = true) }
        viewModelScope.launch {
            try {
                showCatalog(catalogs.reload())
            } finally {
                _state.update { it.copy(catalogBusy = false) }
            }
        }
    }

    private fun showCatalog(loaded: LoadedCatalog) {
        val catalog = loaded.catalog
        val enabled = catalog.agents.count { it.enabled }
        val summary = "Config v${catalog.configVersion}: $enabled of ${catalog.agents.size} agents on, " +
            "${catalog.intents.size} intents, ${catalog.fewShot.size} examples, ${catalog.tools.size} tools, " +
            "${catalog.prompts.size} prompts, ${catalog.workflows.size} workflows, ${catalog.policyRules.size} rules"
        val seed = when (loaded.seed) {
            null -> " (seed files not loaded)"
            is AgentConfigSeeder.Outcome.Rebuilt -> " (rebuilt from seed files)"
            is AgentConfigSeeder.Outcome.UpToDate -> ""
        }
        _state.update {
            it.copy(
                catalogSummary = summary + seed,
                catalogIssues = loaded.issues.map(CatalogIssue::toString),
                catalogOk = loaded.errors.isEmpty(),
            )
        }
    }

    /**
     * Adds made-up health records (doctors, appointments, medications, allergies) and banking records
     * (accounts, transactions) to the signed-in user's vault; a set already there is left alone.
     */
    fun addSampleData() = sampleAction { userId ->
        val added = listOfNotNull(
            sampleData.add(userId)?.let { "health ($it)" },
            bankingSample.add(userId)?.let { "banking ($it)" },
        )
        if (added.isEmpty()) "Sample data is already in your vault." else "Added sample ${added.joinToString(" and ")}."
    }

    /** Removes the made-up records again; real records are untouched. */
    fun removeSampleData() = sampleAction { userId ->
        sampleData.remove(userId)
        bankingSample.remove(userId)
        "Removed the sample health and banking data."
    }

    private fun sampleAction(action: suspend (Long) -> String) {
        if (_state.value.sampleBusy) return
        _state.update { it.copy(sampleBusy = true) }
        viewModelScope.launch {
            val message = try {
                val userId = currentUser.userId()
                if (userId == null) "Sign in first." else action(userId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't change the sample data: ${e.message}"
            }
            _state.update { it.copy(sampleBusy = false, sampleMessage = message) }
            refreshSample()
        }
    }

    private suspend fun refreshSample() {
        val userId = currentUser.userId() ?: return
        // Both sets, so a vault with only the older health samples still offers Add.
        val has = try { sampleData.hasSampleData(userId) && bankingSample.hasSampleData(userId) } catch (e: Exception) { false }
        _state.update { it.copy(hasSampleData = has) }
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
                val schema = schemas.current()
                val rulesRoute = rules.classify(text, schema)
                val started = System.nanoTime()
                val route = router.route(text)
                val millis = (System.nanoTime() - started) / 1_000_000
                addOrReplace(Run(id, text, route.toView(millis, rulesRoute, schema), emptyList()))

                // The orchestrator routes again; the hybrid router's cache makes that free.
                negotiator.submit(UserInput(text)).collect { update ->
                    _state.update { s ->
                        s.copy(runs = s.runs.map { if (it.id == id) it.copy(updates = it.updates + describe(update)) else it })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { s ->
                    s.copy(runs = s.runs.map { if (it.id == id) it.copy(updates = it.updates + "Error: ${e.message}") else it })
                }
            } finally {
                refreshAudit()
                _state.update { it.copy(running = false, input = "") }
            }
        }
    }

    /** Starts the Gemini Nano download (needs a network connection; the model then runs offline). */
    fun downloadModel() {
        if (_state.value.downloading) return
        _state.update { it.copy(downloading = true, nanoDetail = "Downloading Gemini Nano…") }
        viewModelScope.launch {
            val progress = launch { ai.downloadProgress.collect { p -> _state.update { it.copy(nanoDetail = p.label) } } }
            try {
                ai.ensureReady()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(nanoDetail = e.message ?: "Download failed") }
            } finally {
                progress.cancel()
                _state.update { it.copy(downloading = false) }
                refreshNano()
            }
        }
    }

    fun refreshNanoStatus() {
        viewModelScope.launch { refreshNano() }
    }

    private suspend fun refreshNano() {
        val status = try { ai.status() } catch (e: Exception) { OnDeviceAiStatus.Unavailable }
        val detail = when (status) {
            OnDeviceAiStatus.Ready -> "Gemini Nano ready (${ai.modelVariant ?: "default"} model)"
            OnDeviceAiStatus.Downloadable -> "Gemini Nano not downloaded yet. Unsure questions use the rules only."
            OnDeviceAiStatus.Downloading -> "Gemini Nano is downloading. Unsure questions use the rules only."
            OnDeviceAiStatus.Unavailable -> "Gemini Nano is not available on this device. The rules handle everything."
        }
        _state.update { it.copy(nanoStatus = status, nanoDetail = if (it.downloading) it.nanoDetail else detail) }
    }

    private fun addOrReplace(run: Run) = _state.update { s -> s.copy(runs = listOf(run) + s.runs.filterNot { it.id == run.id }) }

    private suspend fun refreshAudit() {
        val userId = currentUser.userId()
        if (userId == null) {
            _state.update { it.copy(signedIn = false, audit = emptyList(), steps = emptyList()) }
            return
        }
        val rows = vault.decisions(userId).take(AUDIT_ROWS)
        val steps = conversations.recentSteps(userId, STEP_ROWS)
        _state.update { it.copy(signedIn = true, audit = rows, steps = steps) }
    }

    private fun Route.toView(millis: Long, rulesRoute: Route, schema: IntentSchema): RouteView {
        val spec = schema.find(industry, intent)
        return RouteView(
            industry = industry?.name ?: "—",
            intent = intent,
            confidence = confidence,
            slots = slots,
            readOnly = spec?.readOnly,
            schemaValid = schema.isValid(this),
            millis = millis,
            source = source,
            note = note,
            rulesSaid = "${rulesRoute.intent} (${(rulesRoute.confidence * 100).toInt()}%)",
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
        const val STEP_ROWS = 20

        val SAMPLES = listOf(
            // Healthcare: answered from the vault by the Healthcare agent (week 4).
            "When is my next appointment?",
            "When do I see Dr. Okafor next?",
            "Show my appointments next week",
            "What medications am I on?",
            "Am I allergic to anything?",
            "Who are my doctors?",
            "What is Dr. Patel's phone number?",
            "Who's my heart guy and how do I reach him?",
            "I need my tooth looked at, can you get me in somewhere next week?",
            // Other industries: no agent yet (Phase 2), so the "can't help yet" reply.
            "How much did I spend last month?",
            "Is my physical therapy visit covered?",
            "What's the weather tomorrow?"
        )
    }
}
