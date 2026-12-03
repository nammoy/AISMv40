package com.app.aisheildme.namtran.tier3_negotiator.config

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyScopeType
import com.app.aisheildme.namtran.tier3_negotiator.config.db.SideEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.StepType
import com.app.aisheildme.namtran.tier3_negotiator.llm.PromptTemplates
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyRuleOverlay
import com.app.aisheildme.namtran.tier3_negotiator.policy.Purpose
import com.app.aisheildme.namtran.tier3_negotiator.router.Slot
import com.app.aisheildme.namtran.tier3_negotiator.workflow.WorkflowCondition
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** One problem found in the configuration. */
data class CatalogIssue(
    val severity: Severity,
    /** The agent the problem belongs to; null for shared items (prompts, tools, rules). */
    val agentCode: String?,
    val message: String,
) {
    enum class Severity {
        /** The item can't be used. An agent with an error is switched off. */
        ERROR,

        /** Works, but probably not as intended. */
        WARNING,
    }

    override fun toString() = "$severity${agentCode?.let { " [$it]" }.orEmpty()}: $message"
}

/**
 * Checks that the configuration only names things the code defines (vault domains, data
 * categories, slots, purposes, tool implementations) and that its own references resolve.
 * It never throws: every problem comes back as a [CatalogIssue].
 *
 * @param toolImplKeys keys of the compiled tools (the Hilt AgentTool map), or null to skip that check.
 * @param handlerKeys keys of escape-hatch Kotlin handlers an agent may name.
 */
class AgentCatalogValidator(
    private val toolImplKeys: Set<String>? = null,
    private val handlerKeys: Set<String> = emptySet(),
) {
    fun validate(catalog: AgentCatalog): List<CatalogIssue> {
        val issues = mutableListOf<CatalogIssue>()
        fun error(agent: String?, message: String) { issues += CatalogIssue(CatalogIssue.Severity.ERROR, agent, message) }
        fun warn(agent: String?, message: String) { issues += CatalogIssue(CatalogIssue.Severity.WARNING, agent, message) }

        val domainNames = VaultDomain.entries.map { it.name }.toSet()
        val slotKeys = Slot.entries.map { it.key }.toSet()
        val purposeNames = Purpose.entries.map { it.name }.toSet()

        // ---- Agents and intents ----
        if (catalog.agents.none { it.enabled }) error(null, "No enabled agents")
        for (agent in catalog.agents) {
            val a = agent.code
            agent.vaultDomains.filterNot { it in domainNames }.forEach { error(a, "unknown vault domain $it") }
            if (agent.handlerKey != null && agent.handlerKey !in handlerKeys) error(a, "unknown handler_key ${agent.handlerKey}")
            if (agent.enabled && agent.intents.none { it.enabled }) warn(a, "has no enabled intents")

            for (intent in agent.intents) {
                val i = intent.code
                if (intent.description.isBlank()) error(a, "$i has no description (the routing prompt needs one)")
                if (!intent.name.matches(NAME)) error(a, "$i: intent names are UPPER_SNAKE_CASE")
                intent.slots.filterNot { it in slotKeys }.forEach { error(a, "$i uses unknown slot $it") }
                if (intent.terms.all.isEmpty()) error(a, "$i has no TERM_ALL terms, so the rule router can never match it")
                intent.terms.all.forEachIndexed { index, group -> if (group.isEmpty()) error(a, "$i term group ${index + 1} is empty") }
                (intent.terms.all.flatten() + intent.terms.any + intent.terms.none)
                    .filterNot { it.matches(TERM) }
                    .forEach { error(a, "$i term \"$it\" must be lowercase letters, digits and single spaces, optionally ending in *") }

                val workflow = intent.workflowCode
                if (workflow != null) {
                    val steps = catalog.workflows[workflow]
                    if (steps == null) {
                        error(a, "$i uses unknown workflow $workflow")
                    } else if (intent.readOnly) {
                        steps.mapNotNull { it.toolCode?.let(catalog::tool) }
                            .filter { it.sideEffect != SideEffect.NONE }
                            .forEach { error(a, "$i is read-only but its workflow calls ${it.code} (${it.sideEffect})") }
                    }
                }
            }

            for (grant in agent.tools) {
                val tool = catalog.tool(grant.toolCode)
                if (tool == null) {
                    error(a, "is granted unknown tool ${grant.toolCode}")
                    continue
                }
                grant.purposes.filterNot { it in purposeNames }.forEach { error(a, "tool ${grant.toolCode}: unknown purpose $it") }
                if (grant.maxCallsPerTask < 1) error(a, "tool ${grant.toolCode}: max_calls_per_task must be at least 1")
                if (tool.vaultDomain != null && tool.vaultDomain !in agent.vaultDomains) {
                    error(a, "tool ${grant.toolCode} reads ${tool.vaultDomain}, which is not one of the agent's vault domains")
                }
            }

            // Every workflow an intent uses may only call tools granted to the agent, and reads at most one vault domain
            // (the policy gate checks one domain per step).
            val granted = agent.tools.map { it.toolCode }.toSet()
            agent.intents.mapNotNull { it.workflowCode }.distinct().forEach { workflow ->
                val steps = catalog.workflows[workflow].orEmpty()
                steps.mapNotNull { it.toolCode }.filterNot { it in granted }.distinct().forEach {
                    error(a, "workflow $workflow calls $it, which is not granted to the agent")
                }
                val domains = steps.mapNotNull { step -> step.toolCode?.let(catalog::tool)?.vaultDomain }.toSortedSet()
                if (domains.size > 1) error(a, "workflow $workflow reads more than one vault domain: ${domains.joinToString()}")
            }

            // A step input "slot.x" must name a slot the intent declares.
            for (intent in agent.intents) {
                val steps = intent.workflowCode?.let { catalog.workflows[it] } ?: continue
                steps.flatMap { it.inputMap.values }.filter { it.startsWith(SLOT_INPUT) }.map { it.removePrefix(SLOT_INPUT) }
                    .filterNot { it in intent.slots }.distinct()
                    .forEach { error(a, "${intent.code}: workflow ${intent.workflowCode} reads slot $it, which the intent doesn't declare") }
                checkSteps(intent.code, intent.workflowCode!!, intent.slots.toSet(), steps, catalog) { error(a, it) }
            }
        }

        // Routing returns an intent by name alone, so names must be unique across agents.
        catalog.intents.groupBy { it.name }.filterValues { it.size > 1 }.forEach { (name, intents) ->
            intents.drop(1).forEach { error(it.agentCode, "intent name $name is also used by ${intents.first().agentCode}") }
        }

        // ---- Few-shot examples ----
        for (example in catalog.fewShot) {
            val code = example.intentCode
            val label = "example \"${example.text}\""
            if (code == null) {
                if (example.slots.isNotEmpty()) error(null, "$label is UNKNOWN but has slots")
            } else {
                val intent = catalog.intent(code)
                if (intent == null) {
                    error(null, "$label names unknown intent $code")
                } else {
                    example.slots.keys.filterNot { it in intent.slots }.forEach { error(intent.agentCode, "$label uses slot $it, which $code doesn't declare") }
                }
            }
            val confidence = example.confidence
            if (confidence != null && confidence !in 0f..1f) error(null, "$label confidence must be between 0 and 1")
        }

        // ---- Tools ----
        for (tool in catalog.tools) {
            val t = "tool ${tool.code}"
            if (tool.vaultDomain != null && tool.vaultDomain !in domainNames) error(null, "$t: unknown vault domain ${tool.vaultDomain}")
            for (code in tool.dataCategories) {
                val category = DataCategory.fromCode(code)
                when {
                    category == null -> error(null, "$t: unknown data category $code")
                    tool.vaultDomain != null && VaultDomain.entries.firstOrNull { it.name == tool.vaultDomain } !in category.domains ->
                        error(null, "$t: data category $code does not belong to ${tool.vaultDomain}")
                }
            }
            if (tool.sideEffect == SideEffect.OUTBOUND && !tool.requiresApproval) error(null, "$t sends data out, so it must require approval")
            if (toolImplKeys != null && tool.enabled && tool.implKey !in toolImplKeys) error(null, "$t: no compiled tool is bound to ${tool.implKey}")
        }
        if (toolImplKeys != null) {
            val described = catalog.tools.map { it.implKey }.toSet()
            (toolImplKeys - described).sorted().forEach { warn(null, "compiled tool $it has no tool_registry row") }
        }

        // ---- Prompts ----
        catalog.prompts.groupBy { it.code }.forEach { (code, versions) ->
            val active = versions.count { it.active }
            if (active != 1) error(versions.first().agentCode, "prompt $code has $active active versions; it needs exactly one")
        }
        for (prompt in catalog.prompts) {
            val p = "prompt ${prompt.code} v${prompt.version}"
            if (prompt.agentCode != null && catalog.agent(prompt.agentCode) == null) error(null, "$p: unknown agent ${prompt.agentCode}")
            if (prompt.temperature !in 0f..1f) error(prompt.agentCode, "$p: temperature must be between 0 and 1")
            if (prompt.maxOutputTokens < 1) error(prompt.agentCode, "$p: max_output_tokens must be positive")
            // Braces that look like a placeholder but aren't one are almost always a typo.
            val stray = Regex("""\{\{[^}]*\}\}""").findAll(prompt.body).map { it.value }.filterNot { CatalogPrompt.PLACEHOLDER.matches(it) }
            stray.forEach { error(prompt.agentCode, "$p: malformed placeholder $it") }
        }

        // The router's prompts must exist and use exactly the placeholders the router fills in.
        for ((code, expected) in PromptTemplates.PLACEHOLDERS) {
            val prompt = catalog.prompt(code)
            if (prompt == null) {
                error(null, "routing prompt $code is missing, so Gemini Nano can't route")
            } else if (prompt.placeholders.toSet() != expected) {
                error(null, "routing prompt $code must use exactly ${expected.sorted()}, not ${prompt.placeholders.sorted()}")
            }
        }

        // ---- Workflows ----
        for ((code, steps) in catalog.workflows) {
            val numbers = steps.map { it.stepNo }.toSet()
            for (step in steps) {
                val s = "workflow $code step ${step.stepNo}"
                when (step.type) {
                    StepType.TOOL -> when {
                        step.toolCode == null -> error(null, "$s: a TOOL step needs a tool")
                        catalog.tool(step.toolCode) == null -> error(null, "$s: unknown tool ${step.toolCode}")
                    }
                    StepType.LLM, StepType.ASK_USER, StepType.ANSWER -> when {
                        step.promptCode == null -> error(null, "$s: a ${step.type} step needs a prompt")
                        catalog.prompt(step.promptCode) == null -> error(null, "$s: unknown or inactive prompt ${step.promptCode}")
                    }
                    StepType.APPROVAL, StepType.BRANCH -> Unit
                }
                if (step.type == StepType.BRANCH && step.condition == null) error(null, "$s: a BRANCH step needs a condition")
                if (step.nextStep != null && step.nextStep !in numbers) error(null, "$s: next step ${step.nextStep} doesn't exist")
                val onFail = step.onFail
                when {
                    onFail == "FAIL" || onFail == "SKIP" -> Unit
                    onFail.startsWith("GOTO:") -> {
                        val target = onFail.removePrefix("GOTO:").toIntOrNull()
                        if (target == null || target !in numbers) error(null, "$s: on_fail $onFail points to no step")
                    }
                    else -> error(null, "$s: on_fail must be FAIL, SKIP or GOTO:<step>")
                }
            }
        }
        val used = catalog.intents.mapNotNull { it.workflowCode }.toSet()
        (catalog.workflows.keys - used).sorted().forEach { warn(null, "workflow $it is not used by any intent") }

        // ---- Policy rules ----
        for (rule in catalog.policyRules) {
            val v = rule.scopeValue
            val known = when (rule.scopeType) {
                PolicyScopeType.AGENT -> catalog.agent(v) != null
                PolicyScopeType.INTENT -> catalog.intent(v) != null
                PolicyScopeType.TOOL -> catalog.tool(v) != null
                PolicyScopeType.DOMAIN -> v in domainNames
                PolicyScopeType.CATEGORY -> DataCategory.fromCode(v) != null
            }
            if (!known) error(null, "policy rule ${rule.code}: unknown ${rule.scopeType.name.lowercase()} $v")
            when (rule.effect) {
                PolicyEffect.WITHHOLD_CATEGORY -> {
                    val category = (rule.params[PolicyRuleOverlay.CATEGORY] as? JsonPrimitive)?.contentOrNull
                    if (category?.let(DataCategory::fromCode) == null) {
                        error(null, "policy rule ${rule.code}: WITHHOLD_CATEGORY needs params.category, a known data category")
                    }
                }
                PolicyEffect.LIMIT -> {
                    val max = (rule.params[PolicyRuleOverlay.MAX_RECORDS] as? JsonPrimitive)?.intOrNull
                    if (max == null || max < 1) error(null, "policy rule ${rule.code}: LIMIT needs params.max_records, a whole number of at least 1")
                }
                else -> Unit
            }
        }

        return issues
    }

    /**
     * Step-level rules of the workflow runner (2.0d): `out.x` inputs, conditions and prompt
     * placeholders must refer to outputs of the workflow or slots of [intent].
     */
    private fun checkSteps(intent: String, workflow: String, slots: Set<String>, steps: List<CatalogStep>, catalog: AgentCatalog, error: (String) -> Unit) {
        val w = "$intent: workflow $workflow"
        val outputs = steps.mapNotNull { it.outputKey }.toSet()
        for (step in steps) {
            val s = "$w step ${step.stepNo}"
            step.outputKey?.let { if (!it.matches(KEY)) error("$s: output_key $it must be lowercase letters, digits and _") }
            step.inputMap.values.filter { it.startsWith(OUTPUT_INPUT) }.map { it.removePrefix(OUTPUT_INPUT) }
                .filterNot { it in outputs }
                .forEach { error("$s reads out.$it, which no step of the workflow produces") }
            step.condition?.let { text ->
                val condition = WorkflowCondition.parse(text)
                if (condition == null) {
                    error("$s: condition \"$text\" isn't one of empty(x), count(x) > n, slot(x) present|missing, yes(x)")
                } else {
                    (condition.outputKeys - outputs).forEach { error("$s: condition reads $it, which no step produces") }
                    (condition.slotKeys - slots).forEach { error("$s: condition reads slot $it, which the intent doesn't declare") }
                }
            }
            if (step.type == StepType.BRANCH && step.nextStep == null) error("$s: a BRANCH step needs a next step to jump to")
            step.promptCode?.let(catalog::prompt)?.placeholders
                ?.filterNot { it in outputs || it in slots }
                ?.forEach { error("$s: prompt ${step.promptCode} uses {{$it}}, which is neither an output of the workflow nor a slot") }
        }
    }

    companion object {
        private val NAME = Regex("[A-Z][A-Z0-9_]*")

        /** How a workflow step input refers to a slot of the route. */
        private const val SLOT_INPUT = "slot."

        /** How a workflow step input refers to an earlier step's output. */
        private const val OUTPUT_INPUT = "out."

        /** An output key, usable as a {{placeholder}}. */
        private val KEY = Regex("[a-z][a-z0-9_]*")

        /** What RuleRouter's normalizer produces: lowercase words separated by single spaces; `*` = prefix. */
        private val TERM = Regex("""[a-z0-9]+( [a-z0-9]+)*\*?""")

        /** Agents that have at least one ERROR and must be switched off. */
        fun failingAgents(issues: List<CatalogIssue>): Set<String> =
            issues.filter { it.severity == CatalogIssue.Severity.ERROR }.mapNotNull { it.agentCode }.toSet()
    }
}
