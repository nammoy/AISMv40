package com.app.aisheildme.namtran.tier3_negotiator.orchestrator

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConversationRole
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConversationTurnEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ExecutionLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ExecutionStatus
import com.app.aisheildme.namtran.tier2_vault.gateway.ConversationVault
import com.app.aisheildme.namtran.tier3_negotiator.ChatHistory
import com.app.aisheildme.namtran.tier3_negotiator.HistoryTurn
import com.app.aisheildme.namtran.tier3_negotiator.NegotiatorFacade
import com.app.aisheildme.namtran.tier3_negotiator.TaskState
import com.app.aisheildme.namtran.tier3_negotiator.TaskSummary
import com.app.aisheildme.namtran.tier3_negotiator.TaskUpdate
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.UserInput
import com.app.aisheildme.namtran.tier3_negotiator.isFinal
import com.app.aisheildme.namtran.tier3_negotiator.memory.Speaker
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyGate
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyRequest
import com.app.aisheildme.namtran.tier3_negotiator.policy.Purpose
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentRouter
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.workflow.StepLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** The signed-in vault user, or null when signed out. */
fun interface CurrentUser {
    suspend fun userId(): Long?
}

/**
 * Tier 3's entry point. Owns a task's lifecycle: receive, route, run the handler's steps, wait for
 * the user, then complete or fail. Every answer passes through the [PolicyGate] before it is shown,
 * so each one has a row in `ai_request_log`.
 *
 * Updates for all tasks go through one in-process bus; [submit] relays its own task's updates until
 * the task ends, including updates produced later by [respond].
 */
@Singleton
class Orchestrator @Inject constructor(
    private val engine: TaskEngine,
    private val store: TaskStore,
    private val router: IntentRouter,
    private val handlers: HandlerRegistry,
    private val gate: PolicyGate,
    private val currentUser: CurrentUser,
    /** Chat history and the execution log (vault v8). */
    private val conversations: ConversationVault = ConversationVault.NONE,
) : NegotiatorFacade {

    private val updates = MutableSharedFlow<TaskUpdate>(extraBufferCapacity = 64)

    /** One chat session = this process's lifetime. */
    private val conversationId = UUID.randomUUID().toString()

    private val recoveryLock = Mutex()
    @Volatile private var recovered = false

    override fun submit(input: UserInput): Flow<TaskUpdate> = channelFlow {
        ensureRecovered()
        val text = input.text.trim()
        val userId = currentUser.userId()
        when {
            userId == null -> {
                send(TaskUpdate.Failed(UUID.randomUUID().toString(), SIGNED_OUT))
                return@channelFlow
            }
            text.isEmpty() -> {
                send(TaskUpdate.Failed(UUID.randomUUID().toString(), EMPTY_INPUT))
                return@channelFlow
            }
        }

        val task = engine.create(userId!!, titleFor(text))
        remember(task.userId, task.taskId, ConversationRole.USER, text)
        // Subscribe before the first step runs so no update is missed.
        val relay = launch(start = CoroutineStart.UNDISPATCHED) {
            updates.filter { it.taskId == task.taskId }
                .transformWhile { emit(it); !it.isFinal }
                .collect { send(it) }
        }

        engine.withTask(task.taskId) { record ->
            publish(TaskUpdate.Progress(record.taskId, WORKING))
            var preCheck: PreCheck? = null
            val result = safely {
                val route = router.route(text)
                val routed = engine.update(record) {
                    copy(
                        industry = route.industry,
                        intent = route.intent,
                        context = context.withSlots(route.slots).withTurn(Speaker.USER, text),
                    )
                }
                val handler = handlers.handlerFor(route)
                val (result, check) = withConsent(routed, route, handler, route.source.name) { scope -> handler.start(scope) }
                preCheck = check
                result
            }
            apply(record.taskId, result, preCheck)
        }
        relay.join()
    }

    override suspend fun respond(taskId: String, answer: UserAnswer) {
        ensureRecovered()
        engine.withTask(taskId) { record ->
            check(record.userId == currentUser.userId()) { "Task $taskId belongs to another user" }
            check(record.state == TaskState.WAITING_FOR_USER) { "Task $taskId is ${record.state}, not waiting for an answer" }

            if (answer is UserAnswer.Cancel) {
                engine.transition(record, TaskState.CANCELLED) { copy(pendingPrompt = null) }
                publish(TaskUpdate.Cancelled(taskId))
                return@withTask
            }

            if (answer is UserAnswer.Text) remember(record.userId, taskId, ConversationRole.USER, answer.text, record)
            val running = engine.transition(record, TaskState.RUNNING) {
                copy(
                    pendingPrompt = null,
                    context = if (answer is UserAnswer.Text) context.withTurn(Speaker.USER, answer.text) else context,
                )
            }
            publish(TaskUpdate.Progress(taskId, WORKING))
            var preCheck: PreCheck? = null
            val result = safely {
                val route = routeOf(running)
                val handler = handlers.handlerFor(route)
                // Consent may have changed while the task waited, so the policy is checked again
                // before the next steps read any vault data.
                val (result, check) = withConsent(running, route, handler, routerSource = null) { scope -> handler.resume(scope, answer) }
                preCheck = check
                result
            }
            apply(taskId, result, preCheck)
        }
    }

    override fun tasks(): Flow<List<TaskSummary>> = flow {
        ensureRecovered()
        val userId = currentUser.userId()
        if (userId == null) emit(emptyList()) else emitAll(store.observe(userId))
    }

    override suspend fun history(limit: Int): ChatHistory {
        ensureRecovered()
        val userId = currentUser.userId() ?: return ChatHistory.EMPTY
        val turns = conversations.recentTurns(userId, limit).map {
            HistoryTurn(fromUser = it.role == ConversationRole.USER, text = it.text, provenance = it.provenance, taskId = it.task_id)
        }
        val waiting = store.inState(TaskState.WAITING_FOR_USER).filter { it.userId == userId }.maxByOrNull { it.updatedAt }
        return ChatHistory(turns, waiting?.taskId, waiting?.pendingPrompt)
    }

    override suspend fun clearHistory(): Int {
        val userId = currentUser.userId() ?: return 0
        return conversations.clearTurns(userId)
    }

    override fun follow(taskId: String): Flow<TaskUpdate> =
        updates.filter { it.taskId == taskId }.transformWhile { emit(it); !it.isFinal }

    /**
     * Runs [step] with the policy decision for the data [handler] declares for [route]. The decision is
     * made (and logged) before the step reads anything; a denial fails the step without running it.
     */
    private suspend fun withConsent(
        record: TaskRecord,
        route: Route,
        handler: TaskHandler,
        routerSource: String?,
        step: suspend (TaskScope) -> StepResult,
    ): Pair<StepResult, PreCheck?> {
        val needs = handler.needs(route)
        if (needs.isEmpty) return step(scopeOf(record, route).copy(log = stepLog(record, route, routerSource, null))) to null
        val request = PolicyRequest(
            userId = record.userId,
            domain = needs.domain,
            categories = needs.categories,
            purpose = Purpose.LOCAL_ANSWER,
            taskId = record.taskId,
            agentCode = route.industry?.name,
            intentCode = route.industry?.let { "${it.name}.${route.intent}" },
            toolCodes = needs.tools,
        )
        val audited = gate.checkAudited(request)
        val decision = audited.decision
        val check = PreCheck(request, decision)
        if (!decision.permitsUse) return StepResult.Fail("$NOT_ALLOWED ${decision.reason}") to check
        return step(scopeOf(record, route).copy(consent = decision, log = stepLog(record, route, routerSource, audited.auditId))) to check
    }

    /** Writes each workflow step of [record] to the execution log. Logging never fails the task. */
    private fun stepLog(record: TaskRecord, route: Route, routerSource: String?, auditId: Long?) = StepLog { e ->
        quietly {
            conversations.logStep(
                ExecutionLogEntity(
                    task_id = record.taskId,
                    ai_request_id = auditId,
                    agent_code = route.industry?.name ?: "-",
                    intent_code = "${route.industry?.name ?: "-"}.${route.intent}",
                    workflow_code = e.workflowCode,
                    step_no = e.stepNo,
                    step_type = e.type.name,
                    tool_code = e.toolCode,
                    prompt_code = e.promptCode,
                    router_source = routerSource,
                    status = ExecutionStatus.valueOf(e.status.name),
                    record_count = e.records,
                    duration_ms = e.durationMs,
                    error_code = e.errorCode,
                ),
            )
        }
    }

    /** Adds a chat turn to the history. A history failure never fails the task. */
    private suspend fun remember(
        userId: Long,
        taskId: String,
        role: ConversationRole,
        text: String,
        record: TaskRecord? = null,
        provenance: String? = null,
    ) = quietly {
        conversations.addTurn(
            ConversationTurnEntity(
                conversation_id = conversationId,
                user_id = userId,
                task_id = taskId,
                role = role,
                text = text,
                agent_code = record?.industry?.name,
                intent_code = record?.intent?.let { "${record.industry?.name ?: "-"}.$it" },
                provenance = provenance,
            ),
        )
    }

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // History and the step log are a record of what happened, not part of the answer.
        }
    }

    /** A policy decision made before a step ran, for the data the step declared. */
    private data class PreCheck(val request: PolicyRequest, val decision: com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision)

    /**
     * Turns a step's result into a state change and an update. Must be called holding the task's lock.
     * An answer built only from data the [preCheck] allowed keeps that decision (one audit row);
     * any other answer goes through the gate now.
     */
    private suspend fun apply(taskId: String, result: StepResult, preCheck: PreCheck? = null) {
        val record = store.get(taskId) ?: throw TaskNotFoundException(taskId)
        when (result) {
            is StepResult.Answer -> {
                val covered = preCheck != null &&
                    preCheck.decision.permitsUse &&
                    result.domain == preCheck.request.domain &&
                    preCheck.decision.allowed.containsAll(result.categories)
                val decision = if (covered) preCheck!!.decision else gate.check(
                    PolicyRequest(
                        userId = record.userId,
                        domain = result.domain,
                        categories = result.categories,
                        purpose = Purpose.LOCAL_ANSWER,
                        taskId = taskId,
                        agentCode = record.industry?.name,
                        intentCode = record.industry?.let { "${it.name}.${record.intent}" },
                    ),
                )
                if (!decision.permitsUse) {
                    fail(record, "${NOT_ALLOWED} ${decision.reason}")
                    return
                }
                val context = (result.context ?: record.context).withTurn(Speaker.ASSISTANT, result.text)
                engine.transition(record, TaskState.COMPLETED) {
                    copy(resultText = result.text, context = context, pendingPrompt = null)
                }
                remember(record.userId, taskId, ConversationRole.ASSISTANT, result.text, record, result.provenance)
                publish(TaskUpdate.Completed(taskId, result.text, result.provenance))
            }
            is StepResult.Ask -> {
                val context = (result.context ?: record.context).withTurn(Speaker.ASSISTANT, result.question)
                engine.transition(record, TaskState.WAITING_FOR_USER) {
                    copy(pendingPrompt = result.question, context = context)
                }
                remember(record.userId, taskId, ConversationRole.ASSISTANT, result.question, record)
                publish(TaskUpdate.NeedsAnswer(taskId, result.question))
            }
            is StepResult.NeedApproval -> {
                engine.transition(record, TaskState.WAITING_FOR_USER) {
                    copy(
                        pendingPrompt = "Approve sharing with ${result.request.recipient}",
                        context = result.context ?: context,
                    )
                }
                remember(record.userId, taskId, ConversationRole.ASSISTANT, "Approve sharing with ${result.request.recipient}: ${result.request.purpose}", record)
                publish(TaskUpdate.NeedsApproval(taskId, result.request))
            }
            is StepResult.Fail -> fail(record, result.reason)
        }
    }

    private suspend fun fail(record: TaskRecord, reason: String) {
        engine.transition(record, TaskState.FAILED) { copy(failureReason = reason, pendingPrompt = null) }
        remember(record.userId, record.taskId, ConversationRole.ASSISTANT, reason, record)
        publish(TaskUpdate.Failed(record.taskId, reason))
    }

    /** Runs a step; an exception from a router or handler fails the task instead of crashing the app. */
    private suspend fun safely(step: suspend () -> StepResult): StepResult = try {
        step()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        StepResult.Fail(STEP_ERROR)
    }

    private suspend fun publish(update: TaskUpdate) = updates.emit(update)

    private suspend fun ensureRecovered() {
        if (recovered) return
        recoveryLock.withLock {
            if (!recovered) {
                engine.recoverInterrupted()
                recovered = true
            }
        }
    }

    private fun scopeOf(record: TaskRecord, route: Route) =
        TaskScope(taskId = record.taskId, userId = record.userId, route = route, context = record.context)

    /** Rebuilds a task's route from what was saved, e.g. when an answer arrives after a restart. */
    private fun routeOf(record: TaskRecord): Route =
        if (record.intent == null) Route.UNKNOWN
        else Route(industry = record.industry, intent = record.intent, slots = record.context.slots, confidence = 1f)

    companion object {
        const val WORKING = "Working on it…"
        const val SIGNED_OUT = "Please sign in first."
        const val EMPTY_INPUT = "Please type a question."
        const val STEP_ERROR = "Something went wrong while working on this. Please try again."
        const val NOT_ALLOWED = "This answer isn't allowed by your privacy settings:"
        private const val MAX_TITLE = 60

        fun titleFor(text: String): String {
            val line = text.lineSequence().first().trim()
            return if (line.length <= MAX_TITLE) line else line.take(MAX_TITLE - 1).trimEnd() + "…"
        }
    }
}
