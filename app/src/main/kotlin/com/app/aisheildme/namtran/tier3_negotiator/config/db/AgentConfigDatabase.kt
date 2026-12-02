package com.app.aisheildme.namtran.tier3_negotiator.config.db

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * The agent framework's configuration: agents, intents, examples, tools, prompts, workflows and
 * business rules. It is separate from the vault on purpose:
 *
 *  - it holds no personal data, so it is not encrypted;
 *  - it is rebuilt from the JSON seed files in the APK whenever their `config_version` changes, so
 *    it needs no migrations and a schema change may simply drop and recreate it.
 *
 * Personal data the framework produces (conversation history, execution log, consent) lives in the
 * encrypted vault instead.
 */
@Database(
    version = 1,
    exportSchema = true,
    entities = [
        ConfigMetaEntity::class,
        AgentRegistryEntity::class,
        IntentRegistryEntity::class,
        IntentExampleEntity::class,
        ToolRegistryEntity::class,
        AgentToolMappingEntity::class,
        PromptTemplateEntity::class,
        WorkflowStepEntity::class,
        PolicyRuleEntity::class,
    ],
)
abstract class AgentConfigDatabase : RoomDatabase() {
    abstract fun dao(): AgentConfigDao

    companion object {
        const val NAME = "agent_config.db"
    }
}
