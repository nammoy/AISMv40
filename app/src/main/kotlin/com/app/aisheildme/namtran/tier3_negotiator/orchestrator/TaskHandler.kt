package com.app.aisheildme.namtran.tier3_negotiator.orchestrator

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier3_negotiator.ApprovalRequest
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.agents.IndustryAgent
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.HealthcareAgent
import com.app.aisheildme.namtran.tier3_negotiator.memory.TaskContext
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import javax.inject.Inject

/** What one step of a task produced. The orchestrator turns it into a state change and a [TaskUpdate]. */
sealed interface StepResult {
    /**
     * A finished answer. [domain] and [categories] name the vault data the answer was built from.
     * If the orchestrator already checked exactly that data before the step ran (see
     * [TaskHandler.needs]), that decision and its audit row stand; otherwise the orchestrator runs
     * the policy gate now (which writes the audit row). Either way the answer has one audit row
     * and is shown only if the policy allows it.
     */
    data class Answer(
        val text: String,
        val provenance: String,
        val domain: VaultDomain? = null,
        val categories: Set<DataCategory> = emptySet(),
        val context: TaskContext? = null,
    ) : StepResult

    /** The task needs a reply from the user before it can go on. */
    data class Ask(val question: String, val context: TaskContext? = null) : StepResult

    /** The task wants to send something and needs the user's approval first. */
    data class NeedApproval(val request: ApprovalRequest, val context: TaskContext? = null) : StepResult

    data class Fail(val reason: String) : StepResult
}

/** The vault data a step will read: one domain and the categories within it. */
data class DataNeeds(val domain: VaultDomain?, val categories: Set<DataCategory>) {
    val isEmpty: Boolean get() = domain == null && categories.isEmpty()

    companion object {
        val NONE = DataNeeds(domain = null, categories = emptySet())
    }
}

/**
 * Everything a handler may look at for one step. [consent] is the policy decision the orchestrator
 * made for [TaskHandler.needs] before the step started: a handler reads only the categories in
 * `consent.allowed`. It is null when the handler declared no needs.
 */
data class TaskScope(
    val taskId: String,
    val userId: Long,
    val route: Route,
    val context: TaskContext,
    val consent: PolicyDecision? = null,
)

/** Runs the steps for one kind of request. */
interface TaskHandler {
    /**
     * The vault data [start] will read for [route]. The orchestrator asks the policy gate about it
     * first (so the decision is logged before any data is touched) and passes the decision in
     * [TaskScope.consent]. Handlers that read nothing keep the default.
     */
    fun needs(route: Route): DataNeeds = DataNeeds.NONE

    suspend fun start(scope: TaskScope): StepResult
    suspend fun resume(scope: TaskScope, answer: UserAnswer): StepResult
}

/** Picks the handler for a route. */
fun interface HandlerRegistry {
    fun handlerFor(route: Route): TaskHandler
}

/** Answers requests no agent handles yet. Reads no vault data. */
class UnsupportedRequestHandler @Inject constructor() : TaskHandler {
    override suspend fun start(scope: TaskScope): StepResult = StepResult.Answer(
        text = REPLY,
        provenance = ON_DEVICE,
    )

    override suspend fun resume(scope: TaskScope, answer: UserAnswer): StepResult = start(scope)

    companion object {
        const val REPLY = "I can't help with that yet. Right now I can answer questions about your " +
            "appointments, medications, doctors and allergies."
        const val ON_DEVICE = "Processed on-device"
    }
}

/** Routes each request to the industry agent that handles it, or to [UnsupportedRequestHandler]. */
class DefaultHandlerRegistry(
    private val unsupported: UnsupportedRequestHandler,
    private val agents: List<IndustryAgent>,
) : HandlerRegistry {

    @Inject constructor(unsupported: UnsupportedRequestHandler, healthcare: HealthcareAgent) :
        this(unsupported, listOf(healthcare))

    override fun handlerFor(route: Route): TaskHandler =
        agents.firstOrNull { it.handles(route) } ?: unsupported
}
