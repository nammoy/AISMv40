package com.app.aisheildme.namtran.tier3_negotiator.workflow

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier3_negotiator.ApprovalRequest
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalog
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogAgent
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogStep
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogTool
import com.app.aisheildme.namtran.tier3_negotiator.config.db.SideEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.StepType
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmResult
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmRuntime
import com.app.aisheildme.namtran.tier3_negotiator.memory.TaskContext
import com.app.aisheildme.namtran.tier3_negotiator.memory.ToolNote
import com.app.aisheildme.namtran.tier3_negotiator.memory.WorkflowProgress
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.DataNeeds
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.StepResult
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskScope
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision
import com.app.aisheildme.namtran.tier3_negotiator.policy.Purpose
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import com.app.aisheildme.namtran.tier3_negotiator.tools.ToolCall

/**
 * Runs a `workflow_steps` workflow for one agent (step 2.0d; delivers 2.5 and 2.6).
 *
 * Steps run in `step_no` order unless `next_step`, a BRANCH or `on_fail: GOTO:<n>` says otherwise.
 * An ASK_USER or APPROVAL step stops the run and saves where it is ([WorkflowProgress] in the task
 * context); [resume] picks up from there, also after the app was killed, because the orchestrator
 * saved that context with the task.
 *
 * Step types: TOOL (a compiled [AgentTool]), LLM (Gemini Nano on the device), ASK_USER (a question,
 * the reply stored under `output_key`), APPROVAL (the approval sheet), BRANCH (jump when its
 * condition holds) and ANSWER (the reply, which ends the workflow). Step inputs are `slot.<key>`,
 * `out.<key>` (an earlier output) or literal text; prompts fill `{{key}}` from outputs and slots.
 *
 * Safety rules stay here in code whatever the configuration says:
 *  - only tools granted to the agent for LOCAL_ANSWER, at most `max_calls_per_task` each per task;
 *  - only tools with no side effect (nothing is written or sent until approvals reach Tier 4);
 *  - each tool sees the policy decision narrowed to the categories it declares;
 *  - at most [MAX_STEPS] steps per run, so a GOTO loop can't spin forever.
 */
class WorkflowRunner(
    private val catalog: AgentCatalog,
    private val agent: CatalogAgent,
    private val tools: Map<String, AgentTool>,
    private val llm: LlmRuntime? = null,
) {

    suspend fun start(scope: TaskScope, workflowCode: String): StepResult {
        val steps = catalog.workflows[workflowCode]?.takeIf { it.isNotEmpty() }
            ?: return StepResult.Fail("The ${agent.displayName} agent has no steps for workflow $workflowCode.")
        return run(scope, steps, scope.context, WorkflowProgress(workflowCode, nextStep = steps.first().stepNo))
    }

    suspend fun resume(scope: TaskScope, answer: UserAnswer, workflowCode: String): StepResult {
        val progress = scope.context.workflow
        val waitingOn = progress?.waitingOn
        if (progress == null || waitingOn == null) return StepResult.Fail(NOTHING_TO_RESUME)
        val steps = catalog.workflows[workflowCode]
        val step = steps?.firstOrNull { it.stepNo == waitingOn }
        if (progress.workflowCode != workflowCode || steps == null || step == null) return StepResult.Fail(CHANGED)

        var p = progress.copy(waitingOn = null)
        when (step.type) {
            StepType.ASK_USER -> {
                val reply = when (answer) {
                    is UserAnswer.Text -> answer.text.trim()
                    UserAnswer.Approve -> "yes"
                    UserAnswer.Reject -> "no"
                    UserAnswer.Cancel -> return StepResult.Fail(CANCELLED)
                }
                // Nothing typed: ask the same question again.
                if (reply.isEmpty()) return ask(step, scope, scope.context, progress)
                step.outputKey?.let { p = p.copy(outputs = p.outputs + (it to reply)) }
            }
            StepType.APPROVAL -> {
                val approved = answer == UserAnswer.Approve || (answer is UserAnswer.Text && WorkflowCondition.isYes(answer.text))
                if (!approved) {
                    when (val jump = onFail(step)) {
                        Jump.Stop -> return StepResult.Fail(NOT_APPROVED)
                        is Jump.To -> p = p.copy(nextStep = jump.step)
                    }
                }
            }
            else -> return StepResult.Fail(NOTHING_TO_RESUME)
        }
        return run(scope, steps, scope.context, p)
    }

    // ---- The loop ----

    private suspend fun run(scope: TaskScope, steps: List<CatalogStep>, context: TaskContext, start: WorkflowProgress): StepResult {
        val byNo = steps.associateBy { it.stepNo }
        val slots = scope.route.slots
        var p = start
        var no: Int? = p.nextStep
        var ran = 0

        while (no != null) {
            if (++ran > MAX_STEPS) return StepResult.Fail("Workflow ${p.workflowCode} ran more than $MAX_STEPS steps; it may loop.")
            val step = byNo[no] ?: return StepResult.Fail("Workflow ${p.workflowCode} has no step $no.")

            val conditionText = step.condition
            if (conditionText != null) {
                val condition = WorkflowCondition.parse(conditionText)
                    ?: return StepResult.Fail("Workflow ${p.workflowCode} step ${step.stepNo} has a condition I can't read.")
                val holds = condition.holds(slots, p.outputs, p.counts)
                if (step.type == StepType.BRANCH) {
                    no = if (holds) step.nextStep ?: following(steps, step) else following(steps, step)
                    continue
                }
                if (!holds) {
                    no = next(steps, step)
                    continue
                }
            } else if (step.type == StepType.BRANCH) {
                no = next(steps, step)
                continue
            }

            when (step.type) {
                StepType.TOOL, StepType.LLM -> {
                    val outcome = if (step.type == StepType.TOOL) callTool(step, scope, p) else callModel(step, slots, p)
                    when (outcome) {
                        is Outcome.Done -> {
                            p = outcome.progress
                            no = next(steps, step)
                        }
                        is Outcome.Refused -> when (val jump = onFail(step)) {
                            Jump.Stop -> return StepResult.Fail(outcome.reason)
                            is Jump.To -> no = jump.step ?: next(steps, step)
                        }
                    }
                }
                StepType.ASK_USER -> return ask(step, scope, context, p.copy(nextStep = next(steps, step)))
                StepType.APPROVAL -> {
                    val waiting = p.copy(nextStep = next(steps, step), waitingOn = step.stepNo)
                    val purpose = step.promptCode?.let { code ->
                        render(code, slots, p).getOrElse { return StepResult.Fail(it.message.orEmpty()) }
                    } ?: "Continue with this request"
                    val request = ApprovalRequest(
                        recipient = step.inputMap["recipient"]?.let { resolve(it, slots, p) } ?: agent.displayName,
                        purpose = purpose,
                        categories = step.inputMap["categories"]?.let { resolve(it, slots, p) }
                            ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
                        policyNote = scope.consent?.reason.orEmpty(),
                    )
                    return StepResult.NeedApproval(request, context.copy(workflow = waiting))
                }
                StepType.ANSWER -> {
                    val code = step.promptCode ?: return StepResult.Fail("Workflow ${p.workflowCode} step ${step.stepNo} has no answer template.")
                    val text = render(code, slots, p).getOrElse { return StepResult.Fail(it.message.orEmpty()) }
                    return finish(scope, steps, context, p, text)
                }
                StepType.BRANCH -> Unit // handled above
            }
        }
        return finish(scope, steps, context, p, null)
    }

    private fun ask(step: CatalogStep, scope: TaskScope, context: TaskContext, progress: WorkflowProgress): StepResult {
        val code = step.promptCode ?: return StepResult.Fail("Workflow ${progress.workflowCode} step ${step.stepNo} has no question.")
        val question = render(code, scope.route.slots, progress).getOrElse { return StepResult.Fail(it.message.orEmpty()) }
        return StepResult.Ask(question, context.copy(workflow = progress.copy(waitingOn = step.stepNo)))
    }

    /** The final answer. Workflow state is dropped from the context, so step outputs aren't kept with the task. */
    private fun finish(scope: TaskScope, steps: List<CatalogStep>, context: TaskContext, p: WorkflowProgress, answerText: String?): StepResult {
        val cleared = context.copy(workflow = null)
        val tool = p.lastTool
        if (tool == null) {
            return if (answerText == null) StepResult.Fail("Workflow ${p.workflowCode} finished without an answer.")
            else StepResult.Answer(text = answerText, provenance = NO_VAULT_DATA, context = cleared)
        }
        val needs = needsOf(catalog, steps)
        return StepResult.Answer(
            text = answerText ?: tool.text,
            provenance = provenance(tool.records, tool.noun),
            domain = needs.domain,
            categories = needs.categories.filter { scope.consent.allows(it) }.toSet(),
            context = cleared,
        )
    }

    // ---- Steps ----

    private sealed interface Outcome {
        data class Done(val progress: WorkflowProgress) : Outcome
        data class Refused(val reason: String) : Outcome
    }

    private suspend fun callTool(step: CatalogStep, scope: TaskScope, p: WorkflowProgress): Outcome {
        val code = step.toolCode ?: return Outcome.Refused("Workflow ${step.workflowCode} step ${step.stepNo} names no tool.")
        val tool = catalog.tool(code)
        val grant = agent.tools.firstOrNull { it.toolCode == code }
        val impl = tool?.let { tools[it.implKey] }
        when {
            tool == null || !tool.enabled -> return Outcome.Refused("The tool $code isn't available.")
            grant == null || Purpose.LOCAL_ANSWER.name !in grant.purposes ->
                return Outcome.Refused("The ${agent.displayName} agent isn't allowed to use $code.")
            tool.sideEffect != SideEffect.NONE -> return Outcome.Refused("The tool $code changes data, which needs your approval; that isn't supported yet.")
            impl == null -> return Outcome.Refused("The tool $code isn't installed in this version of the app.")
        }
        val made = (p.calls[code] ?: 0) + 1
        if (made > grant!!.maxCallsPerTask) return Outcome.Refused("The tool $code was called too many times.")

        val call = ToolCall(
            taskId = scope.taskId,
            userId = scope.userId,
            consent = scope.consent?.narrowedTo(tool!!),
            args = step.inputMap.mapNotNull { (name, source) -> resolve(source, scope.route.slots, p)?.let { name to it } }.toMap(),
        )
        val result = impl!!.invoke(call)
        val key = step.outputKey
        return Outcome.Done(
            p.copy(
                calls = p.calls + (code to made),
                outputs = if (key == null) p.outputs else p.outputs + (key to result.text),
                counts = if (key == null) p.counts else p.counts + (key to result.records),
                lastTool = ToolNote(result.text, result.records, result.recordNoun),
            ),
        )
    }

    /** Gemini Nano on the device. Its output is text for later steps, never an instruction. */
    private suspend fun callModel(step: CatalogStep, slots: Map<String, String>, p: WorkflowProgress): Outcome {
        val code = step.promptCode ?: return Outcome.Refused("Workflow ${step.workflowCode} step ${step.stepNo} has no prompt.")
        val prompt = catalog.prompt(code) ?: return Outcome.Refused("The prompt $code is missing.")
        val text = render(code, slots, p).getOrElse { return Outcome.Refused(it.message.orEmpty()) }
        val runtime = llm ?: return Outcome.Refused(MODEL_UNAVAILABLE)
        return when (val result = runtime.complete(text, prompt.temperature, prompt.maxOutputTokens, LLM_TIMEOUT_MS)) {
            is LlmResult.Text -> {
                val key = step.outputKey
                Outcome.Done(if (key == null) p else p.copy(outputs = p.outputs + (key to result.text.trim())))
            }
            else -> Outcome.Refused(MODEL_UNAVAILABLE)
        }
    }

    // ---- Helpers ----

    private sealed interface Jump {
        data object Stop : Jump

        /** Continue at [step]; null = the failed step's normal next step. */
        data class To(val step: Int?) : Jump
    }

    private fun onFail(step: CatalogStep): Jump = when {
        step.onFail == "SKIP" -> Jump.To(null)
        step.onFail.startsWith("GOTO:") -> step.onFail.removePrefix("GOTO:").toIntOrNull()?.let { Jump.To(it) } ?: Jump.Stop
        else -> Jump.Stop
    }

    /** The step after [step]: its `next_step`, else the next number. */
    private fun next(steps: List<CatalogStep>, step: CatalogStep): Int? = step.nextStep ?: following(steps, step)

    private fun following(steps: List<CatalogStep>, step: CatalogStep): Int? =
        steps.firstOrNull { it.stepNo > step.stepNo }?.stepNo

    /** `slot.<key>` and `out.<key>` are looked up (null when absent); anything else is literal text. */
    private fun resolve(source: String, slots: Map<String, String>, p: WorkflowProgress): String? = when {
        source.startsWith(SLOT_PREFIX) -> slots[source.removePrefix(SLOT_PREFIX)]
        source.startsWith(OUTPUT_PREFIX) -> p.outputs[source.removePrefix(OUTPUT_PREFIX)]
        else -> source
    }

    /** Fills a prompt's `{{key}}` placeholders from step outputs, then slots. */
    private fun render(code: String, slots: Map<String, String>, p: WorkflowProgress): Result<String> {
        val prompt = catalog.prompt(code) ?: return Result.failure(IllegalStateException("The template $code is missing."))
        val values = slots + p.outputs
        val missing = prompt.placeholders.filterNot { it in values }
        if (missing.isNotEmpty()) {
            return Result.failure(IllegalStateException("The template $code needs ${missing.joinToString()}, which this request doesn't have."))
        }
        return Result.success(prompt.render(values.filterKeys { it in prompt.placeholders }))
    }

    companion object {
        const val SLOT_PREFIX = "slot."
        const val OUTPUT_PREFIX = "out."
        const val MAX_STEPS = 50
        const val LLM_TIMEOUT_MS = 20_000L

        const val NO_VAULT_DATA = "Processed on-device · no vault data used"
        const val NOTHING_TO_RESUME = "This question didn't need an answer from you. Please ask it again."
        const val CHANGED = "The steps for this request changed since it started. Please ask it again."
        const val CANCELLED = "Cancelled."
        const val NOT_APPROVED = "You didn't approve this, so nothing was done."
        const val MODEL_UNAVAILABLE = "The on-device model couldn't help with this step."

        /** The vault data [steps] read: their tools' domain and the union of their categories. */
        fun needsOf(catalog: AgentCatalog, steps: List<CatalogStep>): DataNeeds {
            val used = steps.filter { it.type == StepType.TOOL }.mapNotNull { it.toolCode?.let(catalog::tool) }.distinctBy { it.code }
            if (used.isEmpty()) return DataNeeds.NONE
            val domain = used.firstNotNullOfOrNull { tool -> VaultDomain.entries.firstOrNull { it.name == tool.vaultDomain } }
            val categories = used.flatMap { it.dataCategories }.mapNotNull(DataCategory::fromCode).toSet()
            return DataNeeds(domain, categories)
        }

        fun provenance(records: Int, noun: String): String {
            val what = when (records) {
                0 -> "no matching records"
                1 -> "1 $noun record"
                else -> "$records $noun records"
            }
            return "Processed on-device · source: your vault ($what)"
        }

        private fun PolicyDecision?.allows(category: DataCategory): Boolean =
            this != null && permitsUse && category in allowed

        /** The decision as one tool may see it: only the categories that tool declares. */
        private fun PolicyDecision.narrowedTo(tool: CatalogTool): PolicyDecision {
            val declared = tool.dataCategories.mapNotNull(DataCategory::fromCode).toSet()
            return copy(allowed = allowed intersect declared)
        }
    }
}
