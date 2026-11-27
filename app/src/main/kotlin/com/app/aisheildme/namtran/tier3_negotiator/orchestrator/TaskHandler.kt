package com.app.aisheildme.namtran.tier3_negotiator.orchestrator

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier3_negotiator.ApprovalRequest
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.memory.TaskContext
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import javax.inject.Inject

/** What one step of a task produced. The orchestrator turns it into a state change and a [TaskUpdate]. */
sealed interface StepResult {
    /**
     * A finished answer. [domain] and [categories] name the vault data the answer was built from;
     * the orchestrator runs them through the policy gate (which writes the audit row) before the
     * answer is shown.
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

/** Everything a handler may look at for one step. */
data class TaskScope(
    val taskId: String,
    val userId: Long,
    val route: Route,
    val context: TaskContext,
)

/** Runs the steps for one kind of request. Industry agents implement this from week 4. */
interface TaskHandler {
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
        const val REPLY = "I can't help with that yet. Soon I'll be able to answer questions about your " +
            "appointments, medications, doctors and allergies."
        const val ON_DEVICE = "Processed on-device"
    }
}

/** Week 1: every route goes to [UnsupportedRequestHandler]. Agents register here from week 4. */
class DefaultHandlerRegistry @Inject constructor(
    private val unsupported: UnsupportedRequestHandler,
) : HandlerRegistry {
    override fun handlerFor(route: Route): TaskHandler = unsupported
}
