package com.app.aisheildme.namtran.tier3_negotiator.config.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.ForeignKey.Companion.CASCADE
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/*
 * AGENT CONFIGURATION (Phase 2, step 2.0a). These tables describe the app, not the user: which
 * agents exist, what they understand, which tools and prompts they use. They are rebuilt from the
 * JSON seed files in assets/agent_config/ by AgentConfigSeeder and are never edited at runtime.
 * Design: docs/AISMv4_PHASE2_AGENT_FRAMEWORK.md. Columns holding lists or objects store JSON text.
 */

/** How an `intent_examples` row is used. */
enum class ExampleKind {
    /** A term group the rule router requires; terms with the same `group_no` are alternatives. */
    TERM_ALL,

    /** A term that adds a small boost to the rule router's score. */
    TERM_ANY,

    /** A term that rules the intent out. */
    TERM_NONE,

    /** A worked example for the Gemini Nano routing prompt. `intent_code` null means UNKNOWN. */
    FEW_SHOT,
}

enum class ToolKind { VAULT_READ, VAULT_WRITE, LOCAL_ACTION, VENDOR_REQUEST, LLM }

enum class SideEffect { NONE, LOCAL, OUTBOUND }

enum class PromptPurpose { ROUTE, EXTRACT, DRAFT, SUMMARIZE, ANSWER }

enum class StepType { TOOL, LLM, ASK_USER, APPROVAL, ANSWER, BRANCH }

enum class PolicyScopeType { AGENT, INTENT, TOOL, DOMAIN, CATEGORY }

enum class PolicyEffect { DENY, ASK_USER, MINIMIZE, WITHHOLD_CATEGORY, LIMIT }

/** Key/value facts about the loaded configuration, e.g. its `config_version`. */
@Entity(tableName = "config_meta")
data class ConfigMetaEntity(
    @PrimaryKey val meta_key: String,
    val meta_value: String,
)

@Entity(tableName = "agent_registry")
data class AgentRegistryEntity(
    @PrimaryKey val agent_code: String,
    val display_name: String,
    val description: String,
    /** JSON list of VaultDomain names this agent may ever touch. */
    val vault_domains: String,
    /** Null: run by the generic engine. Otherwise the key of a Kotlin TaskHandler. */
    val handler_key: String? = null,
    val enabled: Boolean = true,
    val sort_order: Int,
)

@Entity(
    tableName = "intent_registry",
    foreignKeys = [ForeignKey(AgentRegistryEntity::class, ["agent_code"], ["agent_code"], onDelete = CASCADE)],
    indices = [Index(value = ["agent_code", "name"], unique = true)],
)
data class IntentRegistryEntity(
    /** `<agent_code>.<name>`, e.g. `BANKING.SPENDING_SUMMARY`. */
    @PrimaryKey val intent_code: String,
    val agent_code: String,
    val name: String,
    val description: String,
    /** JSON list of slot keys, e.g. `["time_range"]`. */
    val slots: String,
    val read_only: Boolean = true,
    val workflow_code: String? = null,
    val enabled: Boolean = true,
    val sort_order: Int,
)

@Entity(
    tableName = "intent_examples",
    foreignKeys = [ForeignKey(IntentRegistryEntity::class, ["intent_code"], ["intent_code"], onDelete = CASCADE)],
    indices = [Index("intent_code")],
)
data class IntentExampleEntity(
    /** Assigned in seed-file order, which is also the order examples appear in prompts. */
    @PrimaryKey val example_id: Long,
    /** Null only for a FEW_SHOT example whose answer is UNKNOWN. */
    val intent_code: String?,
    val kind: ExampleKind,
    /** TERM_ALL only. */
    val group_no: Int? = null,
    val text: String,
    /** FEW_SHOT only: JSON object of the slots the example produces. */
    val expected_slots: String? = null,
    /** FEW_SHOT only. */
    val confidence: Float? = null,
)

@Entity(tableName = "tool_registry")
data class ToolRegistryEntity(
    @PrimaryKey val tool_code: String,
    val kind: ToolKind,
    val description: String,
    val vault_domain: String? = null,
    /** JSON list of DataCategory codes the tool reads or sends. */
    val data_categories: String,
    val side_effect: SideEffect,
    val requires_approval: Boolean,
    val input_schema: String = "{}",
    val output_schema: String = "{}",
    /** Key of the compiled AgentTool (bound in step 2.0c). */
    val impl_key: String,
    val enabled: Boolean = true,
)

@Entity(
    tableName = "agent_tool_mapping",
    primaryKeys = ["agent_code", "tool_code"],
    foreignKeys = [
        ForeignKey(AgentRegistryEntity::class, ["agent_code"], ["agent_code"], onDelete = CASCADE),
        ForeignKey(ToolRegistryEntity::class, ["tool_code"], ["tool_code"], onDelete = CASCADE),
    ],
    indices = [Index("tool_code")],
)
data class AgentToolMappingEntity(
    val agent_code: String,
    val tool_code: String,
    /** JSON list of Purpose names. */
    val allowed_purposes: String,
    val max_calls_per_task: Int,
)

@Entity(
    tableName = "prompt_templates",
    primaryKeys = ["template_code", "version"],
    foreignKeys = [ForeignKey(AgentRegistryEntity::class, ["agent_code"], ["agent_code"], onDelete = CASCADE)],
    indices = [Index("agent_code")],
)
data class PromptTemplateEntity(
    val template_code: String,
    val version: Int,
    /** Null: shared by every agent (e.g. the router prompt). */
    val agent_code: String? = null,
    val purpose: PromptPurpose,
    /** Text with `{{placeholder}}`s. */
    val body: String,
    val temperature: Float,
    val max_output_tokens: Int,
    val output_schema: String? = null,
    val active: Boolean = true,
)

@Entity(
    tableName = "workflow_steps",
    primaryKeys = ["workflow_code", "step_no"],
    foreignKeys = [ForeignKey(ToolRegistryEntity::class, ["tool_code"], ["tool_code"])],
    indices = [Index("tool_code")],
)
data class WorkflowStepEntity(
    val workflow_code: String,
    val step_no: Int,
    val step_type: StepType,
    val tool_code: String? = null,
    val prompt_code: String? = null,
    /** JSON object: argument name -> source (`slot.x`, `step.2.items`, or a constant). */
    val input_map: String = "{}",
    val output_key: String? = null,
    val condition: String? = null,
    /** `FAIL`, `SKIP` or `GOTO:<step_no>`. */
    val on_fail: String = "FAIL",
    val next_step: Int? = null,
)

@Entity(tableName = "policy_rules")
data class PolicyRuleEntity(
    @PrimaryKey val rule_code: String,
    val scope_type: PolicyScopeType,
    val scope_value: String,
    val effect: PolicyEffect,
    val params: String = "{}",
    val priority: Int = 0,
    val reason: String,
    val enabled: Boolean = true,
)

/** Everything one seed load produces, inserted together. */
data class AgentConfigRows(
    val configVersion: Int,
    val agents: List<AgentRegistryEntity>,
    val intents: List<IntentRegistryEntity>,
    val examples: List<IntentExampleEntity>,
    val tools: List<ToolRegistryEntity>,
    val agentTools: List<AgentToolMappingEntity>,
    val prompts: List<PromptTemplateEntity>,
    val workflowSteps: List<WorkflowStepEntity>,
    val policyRules: List<PolicyRuleEntity>,
)

@Dao
abstract class AgentConfigDao {

    // ---- Reads (everything the catalog needs) ----

    @Query("SELECT meta_value FROM config_meta WHERE meta_key = :key")
    abstract suspend fun meta(key: String): String?

    @Query("SELECT * FROM agent_registry ORDER BY sort_order, agent_code")
    abstract suspend fun agents(): List<AgentRegistryEntity>

    @Query("SELECT * FROM intent_registry ORDER BY sort_order, intent_code")
    abstract suspend fun intents(): List<IntentRegistryEntity>

    @Query("SELECT * FROM intent_examples ORDER BY example_id")
    abstract suspend fun examples(): List<IntentExampleEntity>

    @Query("SELECT * FROM tool_registry ORDER BY tool_code")
    abstract suspend fun tools(): List<ToolRegistryEntity>

    @Query("SELECT * FROM agent_tool_mapping ORDER BY agent_code, tool_code")
    abstract suspend fun agentTools(): List<AgentToolMappingEntity>

    @Query("SELECT * FROM prompt_templates ORDER BY template_code, version")
    abstract suspend fun prompts(): List<PromptTemplateEntity>

    @Query("SELECT * FROM workflow_steps ORDER BY workflow_code, step_no")
    abstract suspend fun workflowSteps(): List<WorkflowStepEntity>

    @Query("SELECT * FROM policy_rules ORDER BY priority DESC, rule_code")
    abstract suspend fun policyRules(): List<PolicyRuleEntity>

    // ---- Rebuild (AgentConfigSeeder only) ----

    /** Replaces the whole configuration in one transaction. [contentHash] identifies the seed files. */
    @Transaction
    open suspend fun replaceAll(rows: AgentConfigRows, contentHash: String) {
        clearMeta()
        clearPolicyRules()
        clearWorkflowSteps()
        clearPrompts()
        clearAgentTools()
        clearTools()
        clearExamples()
        clearIntents()
        clearAgents()

        insertAgents(rows.agents)
        insertIntents(rows.intents)
        insertExamples(rows.examples)
        insertTools(rows.tools)
        insertAgentTools(rows.agentTools)
        insertPrompts(rows.prompts)
        insertWorkflowSteps(rows.workflowSteps)
        insertPolicyRules(rows.policyRules)
        insertMeta(
            listOf(
                ConfigMetaEntity(META_CONFIG_VERSION, rows.configVersion.toString()),
                ConfigMetaEntity(META_CONTENT_HASH, contentHash),
            ),
        )
    }

    /** Everything as stored, for building the catalog. */
    @Transaction
    open suspend fun loadAll(): AgentConfigRows = AgentConfigRows(
        configVersion = meta(META_CONFIG_VERSION)?.toIntOrNull() ?: 0,
        agents = agents(),
        intents = intents(),
        examples = examples(),
        tools = tools(),
        agentTools = agentTools(),
        prompts = prompts(),
        workflowSteps = workflowSteps(),
        policyRules = policyRules(),
    )

    @Insert protected abstract suspend fun insertMeta(rows: List<ConfigMetaEntity>)
    @Insert protected abstract suspend fun insertAgents(rows: List<AgentRegistryEntity>)
    @Insert protected abstract suspend fun insertIntents(rows: List<IntentRegistryEntity>)
    @Insert protected abstract suspend fun insertExamples(rows: List<IntentExampleEntity>)
    @Insert protected abstract suspend fun insertTools(rows: List<ToolRegistryEntity>)
    @Insert protected abstract suspend fun insertAgentTools(rows: List<AgentToolMappingEntity>)
    @Insert protected abstract suspend fun insertPrompts(rows: List<PromptTemplateEntity>)
    @Insert protected abstract suspend fun insertWorkflowSteps(rows: List<WorkflowStepEntity>)
    @Insert protected abstract suspend fun insertPolicyRules(rows: List<PolicyRuleEntity>)

    @Query("DELETE FROM config_meta") protected abstract suspend fun clearMeta()
    @Query("DELETE FROM policy_rules") protected abstract suspend fun clearPolicyRules()
    @Query("DELETE FROM workflow_steps") protected abstract suspend fun clearWorkflowSteps()
    @Query("DELETE FROM prompt_templates") protected abstract suspend fun clearPrompts()
    @Query("DELETE FROM agent_tool_mapping") protected abstract suspend fun clearAgentTools()
    @Query("DELETE FROM tool_registry") protected abstract suspend fun clearTools()
    @Query("DELETE FROM intent_examples") protected abstract suspend fun clearExamples()
    @Query("DELETE FROM intent_registry") protected abstract suspend fun clearIntents()
    @Query("DELETE FROM agent_registry") protected abstract suspend fun clearAgents()

    companion object {
        const val META_CONFIG_VERSION = "config_version"
        const val META_CONTENT_HASH = "content_hash"
    }
}
