package com.app.aisheildme.namtran.tier3_negotiator.config

import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentConfigRows
import com.app.aisheildme.namtran.tier3_negotiator.config.db.ExampleKind
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyRuleEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyScopeType
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PromptPurpose
import com.app.aisheildme.namtran.tier3_negotiator.config.db.SideEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.StepType
import com.app.aisheildme.namtran.tier3_negotiator.config.db.ToolKind
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * An immutable, in-memory snapshot of the agent configuration. Built once from the config database
 * (or directly from parsed seed rows in tests), so routing and agents never wait on disk.
 *
 * Values that name things defined in code (vault domains, data categories, slots, purposes) are
 * kept as the strings the seed files use; [AgentCatalogValidator] checks that each one resolves.
 */
data class AgentCatalog(
    val configVersion: Int,
    /** Sorted by `sort_order`. */
    val agents: List<CatalogAgent>,
    val tools: List<CatalogTool>,
    val prompts: List<CatalogPrompt>,
    /** Steps of each workflow, in step order. */
    val workflows: Map<String, List<CatalogStep>>,
    /** Highest priority first. */
    val policyRules: List<CatalogPolicyRule>,
    /** Every FEW_SHOT example, in seed order (the order they appear in the routing prompt). */
    val fewShot: List<CatalogExample>,
) {
    /** Every intent of every agent, in seed order. */
    val intents: List<CatalogIntent> = agents.flatMap { it.intents }.sortedBy { it.sortOrder }

    private val agentsByCode = agents.associateBy { it.code }
    private val intentsByCode = intents.associateBy { it.code }
    private val toolsByCode = tools.associateBy { it.code }

    fun agent(code: String): CatalogAgent? = agentsByCode[code]
    fun intent(code: String): CatalogIntent? = intentsByCode[code]
    fun tool(code: String): CatalogTool? = toolsByCode[code]

    /** The active version of a prompt, or null. */
    fun prompt(code: String): CatalogPrompt? = prompts.filter { it.code == code && it.active }.maxByOrNull { it.version }

    /** The same catalog with these agents switched off (used for agents that failed validation). */
    fun disabling(codes: Set<String>): AgentCatalog =
        if (codes.isEmpty()) this else copy(agents = agents.map { if (it.code in codes) it.copy(enabled = false) else it })

    companion object {
        val EMPTY = AgentCatalog(0, emptyList(), emptyList(), emptyList(), emptyMap(), emptyList(), emptyList())

        private val json = Json

        fun from(rows: AgentConfigRows): AgentCatalog {
            val examplesByIntent = rows.examples.groupBy { it.intent_code }
            val fewShot = rows.examples.filter { it.kind == ExampleKind.FEW_SHOT }.map { row ->
                CatalogExample(
                    intentCode = row.intent_code,
                    text = row.text,
                    slots = row.expected_slots?.let(::stringMap).orEmpty(),
                    confidence = row.confidence,
                )
            }

            val intentsByAgent = rows.intents.groupBy { it.agent_code }
            val toolsByAgent = rows.agentTools.groupBy { it.agent_code }

            val agents = rows.agents.sortedWith(compareBy({ it.sort_order }, { it.agent_code })).map { agent ->
                CatalogAgent(
                    code = agent.agent_code,
                    displayName = agent.display_name,
                    description = agent.description,
                    vaultDomains = stringList(agent.vault_domains),
                    handlerKey = agent.handler_key,
                    enabled = agent.enabled,
                    sortOrder = agent.sort_order,
                    intents = intentsByAgent[agent.agent_code].orEmpty().sortedBy { it.sort_order }.map { intent ->
                        val own = examplesByIntent[intent.intent_code].orEmpty()
                        CatalogIntent(
                            code = intent.intent_code,
                            agentCode = intent.agent_code,
                            name = intent.name,
                            description = intent.description,
                            slots = stringList(intent.slots),
                            readOnly = intent.read_only,
                            workflowCode = intent.workflow_code,
                            enabled = intent.enabled,
                            sortOrder = intent.sort_order,
                            terms = TermRule(
                                all = own.filter { it.kind == ExampleKind.TERM_ALL }
                                    .groupBy { it.group_no ?: 0 }.toSortedMap().values
                                    .map { group -> group.map { it.text }.toSet() },
                                any = own.filter { it.kind == ExampleKind.TERM_ANY }.map { it.text }.toSet(),
                                none = own.filter { it.kind == ExampleKind.TERM_NONE }.map { it.text }.toSet(),
                            ),
                            examples = fewShot.filter { it.intentCode == intent.intent_code },
                        )
                    },
                    tools = toolsByAgent[agent.agent_code].orEmpty().map {
                        ToolGrant(it.tool_code, stringList(it.allowed_purposes), it.max_calls_per_task)
                    },
                )
            }

            return AgentCatalog(
                configVersion = rows.configVersion,
                agents = agents,
                tools = rows.tools.map { tool ->
                    CatalogTool(
                        code = tool.tool_code,
                        kind = tool.kind,
                        description = tool.description,
                        vaultDomain = tool.vault_domain,
                        dataCategories = stringList(tool.data_categories),
                        sideEffect = tool.side_effect,
                        requiresApproval = tool.requires_approval,
                        inputSchema = jsonObject(tool.input_schema),
                        outputSchema = jsonObject(tool.output_schema),
                        implKey = tool.impl_key,
                        enabled = tool.enabled,
                    )
                },
                prompts = rows.prompts.map { prompt ->
                    CatalogPrompt(
                        code = prompt.template_code,
                        version = prompt.version,
                        agentCode = prompt.agent_code,
                        purpose = prompt.purpose,
                        body = prompt.body,
                        temperature = prompt.temperature,
                        maxOutputTokens = prompt.max_output_tokens,
                        outputSchema = prompt.output_schema?.let(::jsonObject),
                        active = prompt.active,
                    )
                },
                workflows = rows.workflowSteps.groupBy { it.workflow_code }.mapValues { (_, steps) ->
                    steps.sortedBy { it.step_no }.map { step ->
                        CatalogStep(
                            workflowCode = step.workflow_code,
                            stepNo = step.step_no,
                            type = step.step_type,
                            toolCode = step.tool_code,
                            promptCode = step.prompt_code,
                            inputMap = stringMap(step.input_map),
                            outputKey = step.output_key,
                            condition = step.condition,
                            onFail = step.on_fail,
                            nextStep = step.next_step,
                        )
                    }
                },
                policyRules = rows.policyRules.sortedWith(compareByDescending<PolicyRuleEntity> { it.priority }.thenBy { it.rule_code }).map { rule ->
                    CatalogPolicyRule(
                        code = rule.rule_code,
                        scopeType = rule.scope_type,
                        scopeValue = rule.scope_value,
                        effect = rule.effect,
                        params = jsonObject(rule.params),
                        priority = rule.priority,
                        reason = rule.reason,
                        enabled = rule.enabled,
                    )
                },
                fewShot = fewShot,
            )
        }

        private fun stringList(text: String): List<String> = json.decodeFromString<List<String>>(text)

        private fun jsonObject(text: String): JsonObject = json.decodeFromString<JsonObject>(text)

        private fun stringMap(text: String): Map<String, String> =
            jsonObject(text).mapValues { it.value.jsonPrimitive.content }
    }
}

data class CatalogAgent(
    val code: String,
    val displayName: String,
    val description: String,
    val vaultDomains: List<String>,
    val handlerKey: String?,
    val enabled: Boolean,
    val sortOrder: Int,
    val intents: List<CatalogIntent>,
    val tools: List<ToolGrant>,
)

data class CatalogIntent(
    /** `<agent>.<name>`. */
    val code: String,
    val agentCode: String,
    val name: String,
    val description: String,
    val slots: List<String>,
    val readOnly: Boolean,
    val workflowCode: String?,
    val enabled: Boolean,
    val sortOrder: Int,
    val terms: TermRule,
    val examples: List<CatalogExample>,
)

/** The rule router's matching terms for one intent (same meaning as RuleRouter's `Rule`). */
data class TermRule(
    /** Every group must match; terms within a group are alternatives. */
    val all: List<Set<String>>,
    val any: Set<String>,
    val none: Set<String>,
)

/** A worked example for the routing prompt. [intentCode] null means the answer is UNKNOWN. */
data class CatalogExample(
    val intentCode: String?,
    val text: String,
    val slots: Map<String, String>,
    val confidence: Float?,
)

/** A tool an agent may call, and for which purposes. */
data class ToolGrant(val toolCode: String, val purposes: List<String>, val maxCallsPerTask: Int)

data class CatalogTool(
    val code: String,
    val kind: ToolKind,
    val description: String,
    val vaultDomain: String?,
    val dataCategories: List<String>,
    val sideEffect: SideEffect,
    val requiresApproval: Boolean,
    val inputSchema: JsonObject,
    val outputSchema: JsonObject,
    val implKey: String,
    val enabled: Boolean,
)

data class CatalogPrompt(
    val code: String,
    val version: Int,
    val agentCode: String?,
    val purpose: PromptPurpose,
    val body: String,
    val temperature: Float,
    val maxOutputTokens: Int,
    val outputSchema: JsonObject?,
    val active: Boolean,
) {
    /** The `{{name}}` placeholders in [body], in order of first use. */
    val placeholders: List<String> = PLACEHOLDER.findAll(body).map { it.groupValues[1] }.distinct().toList()

    /**
     * Fills every placeholder. [values] must name exactly the placeholders in [body]: a missing or
     * an extra value is an error, so a template and its caller can't silently drift apart.
     * Callers are responsible for cleaning untrusted text before passing it in.
     */
    fun render(values: Map<String, String>): String {
        val missing = placeholders - values.keys
        val extra = values.keys - placeholders.toSet()
        require(missing.isEmpty() && extra.isEmpty()) {
            "Prompt $code v$version: missing ${missing.sorted()}, unexpected ${extra.sorted()}"
        }
        return PLACEHOLDER.replace(body) { values.getValue(it.groupValues[1]) }
    }

    companion object {
        val PLACEHOLDER = Regex("""\{\{([a-z][a-z0-9_]*)\}\}""")
    }
}

data class CatalogStep(
    val workflowCode: String,
    val stepNo: Int,
    val type: StepType,
    val toolCode: String?,
    val promptCode: String?,
    val inputMap: Map<String, String>,
    val outputKey: String?,
    val condition: String?,
    val onFail: String,
    val nextStep: Int?,
)

data class CatalogPolicyRule(
    val code: String,
    val scopeType: PolicyScopeType,
    val scopeValue: String,
    val effect: PolicyEffect,
    val params: JsonObject,
    val priority: Int,
    val reason: String,
    val enabled: Boolean,
)
