package com.app.aisheildme.namtran.tier3_negotiator.agents

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalog
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogAgent
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogIntent
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogStep
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogTool
import com.app.aisheildme.namtran.tier3_negotiator.config.db.SideEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.StepType
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.DataNeeds
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.StepResult
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskHandler
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskScope
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision
import com.app.aisheildme.namtran.tier3_negotiator.policy.Purpose
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import com.app.aisheildme.namtran.tier3_negotiator.tools.ToolCall
import com.app.aisheildme.namtran.tier3_negotiator.tools.ToolResult

/**
 * Any agent defined in the catalog (step 2.0c): it answers an intent by running the intent's
 * workflow, calling compiled [AgentTool]s for TOOL steps and filling an ANSWER step's prompt.
 *
 * In 2.0c a workflow runs straight through, TOOL and ANSWER steps only; branching, asking the user
 * and approvals come with the workflow runner (2.0d). The rules that keep data safe stay here in
 * code, whatever the configuration says:
 *  - only tools granted to this agent for LOCAL_ANSWER, at most `max_calls_per_task` times each;
 *  - only tools with no side effect (nothing is written or sent until approvals exist);
 *  - each tool sees the policy decision narrowed to the categories it declares, and reads through
 *    a consent-checked reader, so it can't read what the policy gate did not allow.
 */
class GenericAgent(
    private val catalog: AgentCatalog,
    private val agent: CatalogAgent,
    private val tools: Map<String, AgentTool>,
) : TaskHandler {

    /** The vault data the intent's workflow reads: its tools' domain and the union of their categories. */
    override fun needs(route: Route): DataNeeds {
        val steps = workflowOf(route) ?: return DataNeeds.NONE
        val used = toolsOf(steps)
        if (used.isEmpty()) return DataNeeds.NONE
        val domain = used.firstNotNullOfOrNull { tool -> VaultDomain.entries.firstOrNull { it.name == tool.vaultDomain } }
        val categories = used.flatMap { it.dataCategories }.mapNotNull(DataCategory::fromCode).toSet()
        return DataNeeds(domain, categories)
    }

    override suspend fun start(scope: TaskScope): StepResult {
        val route = scope.route
        val intent = intentOf(route) ?: return StepResult.Fail("The ${agent.displayName} agent can't handle ${route.intent}.")
        val steps = intent.workflowCode?.let { catalog.workflows[it] }
            ?: return StepResult.Fail("The ${agent.displayName} agent has no workflow for ${route.intent}.")

        val needs = needs(route)
        val calls = mutableMapOf<String, Int>()
        val outputs = mutableMapOf<String, String>()
        var lastTool: ToolResult? = null
        var answerText: String? = null

        for (step in steps) {
            when (step.type) {
                StepType.TOOL -> {
                    val result = callTool(step, scope, calls).getOrElse { return StepResult.Fail(it.message.orEmpty()) }
                    lastTool = result
                    step.outputKey?.let { outputs[it] = result.text }
                }
                StepType.ANSWER -> {
                    val prompt = step.promptCode?.let(catalog::prompt)
                        ?: return StepResult.Fail("The answer template ${step.promptCode} is missing.")
                    answerText = prompt.render(outputs.filterKeys { it in prompt.placeholders })
                }
                else -> return StepResult.Fail("${step.type} steps aren't supported yet (workflow ${step.workflowCode}).")
            }
        }

        val tool = lastTool
        return when {
            tool == null -> StepResult.Answer(text = answerText ?: "", provenance = NO_VAULT_DATA)
            else -> StepResult.Answer(
                text = answerText ?: tool.text,
                provenance = provenance(tool),
                domain = needs.domain,
                categories = needs.categories.filter { scope.consent.allows(it) }.toSet(),
            )
        }
    }

    /** Read-only workflows never ask the user anything, so there is nothing to resume (until 2.0d). */
    override suspend fun resume(scope: TaskScope, answer: UserAnswer): StepResult =
        StepResult.Fail("This question didn't need an answer from you. Please ask it again.")

    // ---- Tool calls ----

    private suspend fun callTool(step: CatalogStep, scope: TaskScope, calls: MutableMap<String, Int>): Result<ToolResult> {
        val code = step.toolCode ?: return refuse("Workflow ${step.workflowCode} step ${step.stepNo} names no tool.")
        val tool = catalog.tool(code)
        val grant = agent.tools.firstOrNull { it.toolCode == code }
        val impl = tool?.let { tools[it.implKey] }
        when {
            tool == null || !tool.enabled -> return refuse("The tool $code isn't available.")
            grant == null || Purpose.LOCAL_ANSWER.name !in grant.purposes ->
                return refuse("The ${agent.displayName} agent isn't allowed to use $code.")
            tool.sideEffect != SideEffect.NONE -> return refuse("The tool $code changes data, which needs your approval; that isn't supported yet.")
            impl == null -> return refuse("The tool $code isn't installed in this version of the app.")
        }
        val made = (calls[code] ?: 0) + 1
        if (made > grant!!.maxCallsPerTask) return refuse("The tool $code was called too many times.")
        calls[code] = made

        val call = ToolCall(
            taskId = scope.taskId,
            userId = scope.userId,
            consent = scope.consent?.narrowedTo(tool!!),
            args = step.inputMap.mapNotNull { (name, source) -> resolve(source, scope.route)?.let { name to it } }.toMap(),
        )
        return Result.success(impl!!.invoke(call))
    }

    /** `slot.<key>` is the route's slot value (left out when absent); anything else is a literal. */
    private fun resolve(source: String, route: Route): String? =
        if (source.startsWith(SLOT_PREFIX)) route.slots[source.removePrefix(SLOT_PREFIX)] else source

    private fun refuse(message: String): Result<ToolResult> = Result.failure(IllegalStateException(message))

    // ---- Catalog lookups ----

    private fun intentOf(route: Route): CatalogIntent? =
        catalog.intent("${agent.code}.${route.intent}")?.takeIf { it.enabled && it.agentCode == agent.code }

    private fun workflowOf(route: Route): List<CatalogStep>? =
        intentOf(route)?.workflowCode?.let { catalog.workflows[it] }

    private fun toolsOf(steps: List<CatalogStep>): List<CatalogTool> =
        steps.filter { it.type == StepType.TOOL }.mapNotNull { it.toolCode?.let(catalog::tool) }.distinctBy { it.code }

    companion object {
        const val SLOT_PREFIX = "slot."
        const val NO_VAULT_DATA = "Processed on-device · no vault data used"

        fun provenance(result: ToolResult): String {
            val records = when (result.records) {
                0 -> "no matching records"
                1 -> "1 ${result.recordNoun} record"
                else -> "${result.records} ${result.recordNoun} records"
            }
            return "Processed on-device · source: your vault ($records)"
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
