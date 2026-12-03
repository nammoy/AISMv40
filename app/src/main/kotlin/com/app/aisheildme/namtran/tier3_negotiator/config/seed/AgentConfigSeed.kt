package com.app.aisheildme.namtran.tier3_negotiator.config.seed

import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentConfigRows
import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentRegistryEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentToolMappingEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.ExampleKind
import com.app.aisheildme.namtran.tier3_negotiator.config.db.IntentExampleEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.IntentRegistryEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyRuleEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyScopeType
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PromptPurpose
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PromptTemplateEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.SideEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.StepType
import com.app.aisheildme.namtran.tier3_negotiator.config.db.ToolKind
import com.app.aisheildme.namtran.tier3_negotiator.config.db.ToolRegistryEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.WorkflowStepEntity
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Reads one seed file, by its path under `assets/agent_config/`. */
fun interface AgentConfigSource {
    fun read(path: String): String
}

/** A seed file could not be read or makes no sense. The message names the file. */
class AgentConfigSeedException(message: String, cause: Throwable? = null) : Exception(message, cause)

// ---- File format (see docs/AISMv4_PHASE2_AGENT_FRAMEWORK.md, section 3.1) ----

@Serializable
data class SeedManifest(
    @SerialName("config_version") val configVersion: Int,
    val files: List<String>,
)

@Serializable
data class SeedFile(
    /** Named term lists; a term `@NAME` in any file expands to the list. */
    val vocabularies: Map<String, List<String>> = emptyMap(),
    /** The agent this file's intents, mappings and prompts belong to. */
    val agent: SeedAgent? = null,
    val intents: List<SeedIntent> = emptyList(),
    /** FEW_SHOT examples not tied to this file's agent (e.g. ones whose answer is UNKNOWN). */
    val examples: List<SeedFewShot> = emptyList(),
    val tools: List<SeedTool> = emptyList(),
    @SerialName("agent_tools") val agentTools: List<SeedAgentTool> = emptyList(),
    val prompts: List<SeedPrompt> = emptyList(),
    val workflows: List<SeedWorkflow> = emptyList(),
    @SerialName("policy_rules") val policyRules: List<SeedPolicyRule> = emptyList(),
)

@Serializable
data class SeedAgent(
    val code: String,
    @SerialName("display_name") val displayName: String,
    val description: String,
    @SerialName("vault_domains") val vaultDomains: List<String>,
    @SerialName("handler_key") val handlerKey: String? = null,
    val enabled: Boolean = true,
    @SerialName("sort_order") val sortOrder: Int,
)

@Serializable
data class SeedIntent(
    val name: String,
    val description: String,
    val slots: List<String> = emptyList(),
    @SerialName("read_only") val readOnly: Boolean = true,
    val workflow: String? = null,
    val enabled: Boolean = true,
    val terms: SeedTerms = SeedTerms(),
    val examples: List<SeedIntentExample> = emptyList(),
)

@Serializable
data class SeedTerms(
    val all: List<List<String>> = emptyList(),
    val any: List<String> = emptyList(),
    val none: List<String> = emptyList(),
)

@Serializable
data class SeedIntentExample(
    val text: String,
    val slots: Map<String, String> = emptyMap(),
    val confidence: Float? = null,
)

@Serializable
data class SeedFewShot(
    /** `<agent>.<intent>`, or null for UNKNOWN. */
    val intent: String? = null,
    val text: String,
    val slots: Map<String, String> = emptyMap(),
    val confidence: Float? = null,
)

@Serializable
data class SeedTool(
    val code: String,
    val kind: ToolKind,
    val description: String,
    @SerialName("vault_domain") val vaultDomain: String? = null,
    @SerialName("data_categories") val dataCategories: List<String> = emptyList(),
    @SerialName("side_effect") val sideEffect: SideEffect,
    @SerialName("requires_approval") val requiresApproval: Boolean = false,
    @SerialName("input_schema") val inputSchema: JsonObject = JsonObject(emptyMap()),
    @SerialName("output_schema") val outputSchema: JsonObject = JsonObject(emptyMap()),
    @SerialName("impl_key") val implKey: String,
    val enabled: Boolean = true,
)

@Serializable
data class SeedAgentTool(
    val tool: String,
    @SerialName("allowed_purposes") val allowedPurposes: List<String> = listOf("LOCAL_ANSWER"),
    @SerialName("max_calls_per_task") val maxCallsPerTask: Int = 5,
)

@Serializable
data class SeedPrompt(
    val code: String,
    val version: Int = 1,
    /** True: shared by every agent even when the file has an agent. */
    val shared: Boolean = false,
    val purpose: PromptPurpose,
    /** The text as a list of lines (easier to read and diff in JSON); joined with newlines. */
    val body: List<String>,
    /** Model settings; only used when the prompt is sent to the model (a fixed ANSWER text never is). */
    val temperature: Float = 0f,
    @SerialName("max_output_tokens") val maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS,
    @SerialName("output_schema") val outputSchema: JsonObject? = null,
    val active: Boolean = true,
) {
    companion object {
        const val DEFAULT_MAX_OUTPUT_TOKENS = 256
    }
}

@Serializable
data class SeedWorkflow(
    val code: String,
    val steps: List<SeedStep>,
)

@Serializable
data class SeedStep(
    val type: StepType,
    val tool: String? = null,
    val prompt: String? = null,
    val input: Map<String, String> = emptyMap(),
    val output: String? = null,
    val condition: String? = null,
    @SerialName("on_fail") val onFail: String = "FAIL",
    val next: Int? = null,
)

@Serializable
data class SeedPolicyRule(
    val code: String,
    @SerialName("scope_type") val scopeType: PolicyScopeType,
    @SerialName("scope_value") val scopeValue: String,
    val effect: PolicyEffect,
    val params: JsonObject = JsonObject(emptyMap()),
    val priority: Int = 0,
    val reason: String,
    val enabled: Boolean = true,
)

/**
 * Turns the seed files into table rows. Pure: no database, no Android. Structural problems
 * (bad JSON, an unknown `@vocabulary`, intents without an agent, duplicate codes) throw
 * [AgentConfigSeedException]; meaning-level checks are [com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalogValidator]'s job.
 */
object AgentConfigSeedParser {

    const val MANIFEST = "manifest.json"

    private val json = Json { ignoreUnknownKeys = false }

    fun readManifest(source: AgentConfigSource): SeedManifest = decode(MANIFEST, source)

    fun parse(source: AgentConfigSource): AgentConfigRows {
        val manifest = readManifest(source)
        val files = manifest.files.map { path -> path to decode<SeedFile>(path, source) }

        val vocabularies = mutableMapOf<String, List<String>>()
        for ((path, file) in files) {
            for ((name, terms) in file.vocabularies) {
                if (vocabularies.put(name, terms) != null) fail(path, "vocabulary @$name is defined twice")
            }
        }

        val agents = mutableListOf<AgentRegistryEntity>()
        val intents = mutableListOf<IntentRegistryEntity>()
        val examples = mutableListOf<IntentExampleEntity>()
        val tools = mutableListOf<ToolRegistryEntity>()
        val agentTools = mutableListOf<AgentToolMappingEntity>()
        val prompts = mutableListOf<PromptTemplateEntity>()
        val steps = mutableListOf<WorkflowStepEntity>()
        val rules = mutableListOf<PolicyRuleEntity>()
        var nextExampleId = 1L
        var nextIntentOrder = 1

        fun example(intentCode: String?, kind: ExampleKind, text: String, group: Int? = null, slots: Map<String, String>? = null, confidence: Float? = null) {
            examples += IntentExampleEntity(
                example_id = nextExampleId++,
                intent_code = intentCode,
                kind = kind,
                group_no = group,
                text = text,
                expected_slots = slots?.let { slotJson(it) },
                confidence = confidence,
            )
        }

        for ((path, file) in files) {
            val agent = file.agent
            if (agent != null) {
                agents += AgentRegistryEntity(
                    agent_code = agent.code,
                    display_name = agent.displayName,
                    description = agent.description,
                    vault_domains = list(agent.vaultDomains),
                    handler_key = agent.handlerKey,
                    enabled = agent.enabled,
                    sort_order = agent.sortOrder,
                )
            } else if (file.intents.isNotEmpty() || file.agentTools.isNotEmpty()) {
                fail(path, "intents and agent_tools need an \"agent\" in the same file")
            }

            for (intent in file.intents) {
                val code = "${agent!!.code}.${intent.name}"
                intents += IntentRegistryEntity(
                    intent_code = code,
                    agent_code = agent.code,
                    name = intent.name,
                    description = intent.description,
                    slots = list(intent.slots),
                    read_only = intent.readOnly,
                    workflow_code = intent.workflow,
                    enabled = intent.enabled,
                    sort_order = nextIntentOrder++,
                )
                intent.terms.all.forEachIndexed { index, group ->
                    expand(path, code, group, vocabularies).forEach { example(code, ExampleKind.TERM_ALL, it, group = index + 1) }
                }
                expand(path, code, intent.terms.any, vocabularies).forEach { example(code, ExampleKind.TERM_ANY, it) }
                expand(path, code, intent.terms.none, vocabularies).forEach { example(code, ExampleKind.TERM_NONE, it) }
                intent.examples.forEach { example(code, ExampleKind.FEW_SHOT, it.text, slots = it.slots, confidence = it.confidence) }
            }

            file.examples.forEach { example(it.intent, ExampleKind.FEW_SHOT, it.text, slots = it.slots, confidence = it.confidence) }

            file.tools.forEach { tool ->
                tools += ToolRegistryEntity(
                    tool_code = tool.code,
                    kind = tool.kind,
                    description = tool.description,
                    vault_domain = tool.vaultDomain,
                    data_categories = list(tool.dataCategories),
                    side_effect = tool.sideEffect,
                    requires_approval = tool.requiresApproval,
                    input_schema = tool.inputSchema.toString(),
                    output_schema = tool.outputSchema.toString(),
                    impl_key = tool.implKey,
                    enabled = tool.enabled,
                )
            }
            file.agentTools.forEach { mapping ->
                agentTools += AgentToolMappingEntity(
                    agent_code = agent!!.code,
                    tool_code = mapping.tool,
                    allowed_purposes = list(mapping.allowedPurposes),
                    max_calls_per_task = mapping.maxCallsPerTask,
                )
            }
            file.prompts.forEach { prompt ->
                prompts += PromptTemplateEntity(
                    template_code = prompt.code,
                    version = prompt.version,
                    agent_code = if (prompt.shared) null else agent?.code,
                    purpose = prompt.purpose,
                    body = prompt.body.joinToString("\n"),
                    temperature = prompt.temperature,
                    max_output_tokens = prompt.maxOutputTokens,
                    output_schema = prompt.outputSchema?.toString(),
                    active = prompt.active,
                )
            }
            file.workflows.forEach { workflow ->
                workflow.steps.forEachIndexed { index, step ->
                    steps += WorkflowStepEntity(
                        workflow_code = workflow.code,
                        step_no = index + 1,
                        step_type = step.type,
                        tool_code = step.tool,
                        prompt_code = step.prompt,
                        input_map = JsonObject(step.input.mapValues { JsonPrimitive(it.value) }).toString(),
                        output_key = step.output,
                        condition = step.condition,
                        on_fail = step.onFail,
                        next_step = step.next,
                    )
                }
            }
            file.policyRules.forEach { rule ->
                rules += PolicyRuleEntity(
                    rule_code = rule.code,
                    scope_type = rule.scopeType,
                    scope_value = rule.scopeValue,
                    effect = rule.effect,
                    params = rule.params.toString(),
                    priority = rule.priority,
                    reason = rule.reason,
                    enabled = rule.enabled,
                )
            }
        }

        unique("agent", agents.map { it.agent_code })
        unique("intent", intents.map { it.intent_code })
        unique("tool", tools.map { it.tool_code })
        unique("agent tool mapping", agentTools.map { "${it.agent_code}/${it.tool_code}" })
        unique("prompt", prompts.map { "${it.template_code} v${it.version}" })
        unique("workflow step", steps.map { "${it.workflow_code}#${it.step_no}" })
        unique("policy rule", rules.map { it.rule_code })

        // Rows in the order AgentConfigDao.loadAll reads them back, so a round trip through the database is exact.
        return AgentConfigRows(
            configVersion = manifest.configVersion,
            agents = agents.sortedWith(compareBy({ it.sort_order }, { it.agent_code })),
            intents = intents.sortedWith(compareBy({ it.sort_order }, { it.intent_code })),
            examples = examples,
            tools = tools.sortedBy { it.tool_code },
            agentTools = agentTools.sortedWith(compareBy({ it.agent_code }, { it.tool_code })),
            prompts = prompts.sortedWith(compareBy({ it.template_code }, { it.version })),
            workflowSteps = steps.sortedWith(compareBy({ it.workflow_code }, { it.step_no })),
            policyRules = rules.sortedWith(compareByDescending<PolicyRuleEntity> { it.priority }.thenBy { it.rule_code }),
        )
    }

    /** Expands `@NAME` references and removes repeats, keeping the first occurrence's order. */
    private fun expand(path: String, intent: String, terms: List<String>, vocabularies: Map<String, List<String>>): List<String> =
        terms.flatMap { term ->
            if (term.startsWith("@")) {
                vocabularies[term.drop(1)] ?: fail(path, "$intent uses unknown vocabulary $term")
            } else {
                listOf(term)
            }
        }.distinct()

    private fun unique(what: String, keys: List<String>) {
        val repeated = keys.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        if (repeated.isNotEmpty()) throw AgentConfigSeedException("Duplicate $what: ${repeated.joinToString()}")
    }

    private inline fun <reified T> decode(path: String, source: AgentConfigSource): T {
        val text = try {
            source.read(path)
        } catch (e: Exception) {
            throw AgentConfigSeedException("$path: can't be read (${e.message})", e)
        }
        return try {
            json.decodeFromString<T>(text)
        } catch (e: Exception) {
            throw AgentConfigSeedException("$path: ${e.message}", e)
        }
    }

    private fun fail(path: String, message: String): Nothing = throw AgentConfigSeedException("$path: $message")

    internal fun list(values: List<String>): String = Json.encodeToString(values)

    internal fun slotJson(slots: Map<String, String>): String =
        JsonObject(slots.mapValues { JsonPrimitive(it.value) }).toString()
}
