package com.app.aisheildme.namtran.tier3_negotiator.orchestrator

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
) : NegotiatorFacade {

    private val updates = MutableSharedFlow<TaskUpdate>(extraBufferCapacity = 64)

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
                val (result, check) = withConsent(routed, route, handler) { scope -> handler.start(scope) }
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
                val (result, check) = withConsent(running, route, handler) { scope -> handler.resume(scope, answer) }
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

    /**
     * Runs [step] with the policy decision for the data [handler] declares for [route]. The decision is
     * made (and logged) before the step reads anything; a denial fails the step without running it.
     */
    private suspend fun withConsent(
        record: TaskRecord,
        route: Route,
        handler: TaskHandler,
        step: suspend (TaskScope) -> StepResult,
    ): Pair<StepResult, PreCheck?> {
        val needs = handler.needs(route)
        if (needs.isEmpty) return step(scopeOf(record, route)) to null
        val request = PolicyRequest(
            userId = record.userId,
            domain = needs.domain,
            categories = needs.categories,
            purpose = Purpose.LOCAL_ANSWER,
            taskId = record.taskId,
        )
        val decision = gate.check(request)
        val check = PreCheck(request, decision)
        if (!decision.permitsUse) return StepResult.Fail("$NOT_ALLOWED ${decision.reason}") to check
        return step(scopeOf(record, route).copy(consent = decision)) to check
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
                publish(TaskUpdate.Completed(taskId, result.text, result.provenance))
            }
            is StepResult.Ask -> {
                val context = (result.context ?: record.context).withTurn(Speaker.ASSISTANT, result.question)
                engine.transition(record, TaskState.WAITING_FOR_USER) {
                    copy(pendingPrompt = result.question, context = context)
                }
                publish(TaskUpdate.NeedsAnswer(taskId, result.question))
            }
            is StepResult.NeedApproval -> {
                engine.transition(record, TaskState.WAITING_FOR_USER) {
                    copy(
                        pendingPrompt = "Approve sharing with ${result.request.recipient}",
                        context = result.context ?: context,
                    )
                }
                publish(TaskUpdate.NeedsApproval(taskId, result.request))
            }
            is StepResult.Fail -> fail(record, result.reason)
        }
    }

    private suspend fun fail(record: TaskRecord, reason: String) {
        engine.transition(record, TaskState.FAILED) { copy(failureReason = reason, pendingPrompt = null) }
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
