package com.app.aisheildme.namtran.tier3_negotiator.agents

import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalog
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogAgent
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogIntent
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmRuntime
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.DataNeeds
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.StepResult
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskHandler
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskScope
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import com.app.aisheildme.namtran.tier3_negotiator.workflow.WorkflowRunner

/**
 * Any agent defined in the catalog (step 2.0c): it answers an intent by running the intent's
 * workflow on a [WorkflowRunner] (step 2.0d), which calls compiled [AgentTool]s, asks the user,
 * requests approval and fills answer templates. The safety rules live in the runner.
 */
class GenericAgent(
    private val catalog: AgentCatalog,
    private val agent: CatalogAgent,
    tools: Map<String, AgentTool>,
    llm: LlmRuntime? = null,
) : TaskHandler {

    private val runner = WorkflowRunner(catalog, agent, tools, llm)

    /** The vault data the intent's workflow reads: its tools' domain and the union of their categories. */
    override fun needs(route: Route): DataNeeds {
        val steps = intentOf(route)?.workflowCode?.let { catalog.workflows[it] } ?: return DataNeeds.NONE
        return WorkflowRunner.needsOf(catalog, steps)
    }

    override suspend fun start(scope: TaskScope): StepResult {
        val route = scope.route
        val intent = intentOf(route) ?: return StepResult.Fail("The ${agent.displayName} agent can't handle ${route.intent}.")
        val workflow = intent.workflowCode
            ?: return StepResult.Fail("The ${agent.displayName} agent has no workflow for ${route.intent}.")
        return runner.start(scope, workflow)
    }

    /** Carries on a workflow that was waiting for the user's reply or approval. */
    override suspend fun resume(scope: TaskScope, answer: UserAnswer): StepResult {
        val workflow = intentOf(scope.route)?.workflowCode ?: return StepResult.Fail(WorkflowRunner.NOTHING_TO_RESUME)
        return runner.resume(scope, answer, workflow)
    }

    private fun intentOf(route: Route): CatalogIntent? =
        catalog.intent("${agent.code}.${route.intent}")?.takeIf { it.enabled && it.agentCode == agent.code }

    companion object {
        const val NO_VAULT_DATA = WorkflowRunner.NO_VAULT_DATA
    }
}
