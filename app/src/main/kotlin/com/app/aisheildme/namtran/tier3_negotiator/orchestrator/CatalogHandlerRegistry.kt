package com.app.aisheildme.namtran.tier3_negotiator.orchestrator

import com.app.aisheildme.namtran.tier3_negotiator.agents.GenericAgent
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalog
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalogProvider
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmRuntime
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import javax.inject.Inject

/**
 * Picks the handler for a route from the agent catalog (step 2.0c):
 *  - an agent with a `handler_key` gets that compiled handler (the escape hatch);
 *  - otherwise an enabled intent with a workflow runs on [GenericAgent];
 *  - anything else (unknown, switched off, no workflow yet) gets [UnsupportedRequestHandler].
 */
class CatalogHandlerRegistry(
    private val catalog: suspend () -> AgentCatalog,
    private val tools: Map<String, AgentTool>,
    private val handlers: Map<String, TaskHandler>,
    private val unsupported: UnsupportedRequestHandler,
    /** Gemini Nano for LLM workflow steps; null in tests that don't need it. */
    private val llm: LlmRuntime? = null,
) : HandlerRegistry {

    @Inject constructor(
        catalogs: AgentCatalogProvider,
        tools: Map<String, @JvmSuppressWildcards AgentTool>,
        handlers: Map<String, @JvmSuppressWildcards TaskHandler>,
        unsupported: UnsupportedRequestHandler,
        llm: LlmRuntime,
    ) : this({ catalogs.get().catalog }, tools, handlers, unsupported, llm)

    override suspend fun handlerFor(route: Route): TaskHandler {
        val industry = route.industry
        if (route.isUnknown || industry == null) return unsupported
        val current = catalog()
        val agent = current.agent(industry.name)?.takeIf { it.enabled } ?: return unsupported
        agent.handlerKey?.let { return handlers[it] ?: unsupported }
        val intent = current.intent("${agent.code}.${route.intent}")?.takeIf { it.enabled } ?: return unsupported
        if (intent.workflowCode == null) return unsupported
        return GenericAgent(current, agent, tools, llm)
    }
}
