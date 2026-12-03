package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.ForeignKey.Companion.CASCADE
import androidx.room.ForeignKey.Companion.SET_NULL
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/*
 * CONVERSATION HISTORY and EXECUTION LOG (v8, agent framework step 2.0e). Like negotiator_task these
 * are Tier 3's own records, kept in the encrypted vault:
 *  - conversation_history: what the user typed and what the assistant replied, so the chat can be
 *    restored. Kept for a limited time and the user can clear it.
 *  - execution_log: one row per workflow step: what ran, never the data values it read or wrote.
 *    ai_request_log stays the authoritative policy audit.
 */

enum class ConversationRole { USER, ASSISTANT }

/** How a workflow step ended. */
enum class ExecutionStatus { OK, ASKED, AWAITING_APPROVAL, DENIED, FAILED, SKIPPED }

@Entity(
    tableName = "conversation_history",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
        ForeignKey(NegotiatorTaskEntity::class, ["task_id"], ["task_id"], onDelete = SET_NULL),
    ],
    indices = [
        Index(value = ["user_id", "created_at"], name = "idx_conversation_user_date"),
        Index(value = ["task_id"], name = "idx_conversation_task"),
    ],
)
data class ConversationTurnEntity(
    @PrimaryKey(autoGenerate = true) val turn_id: Long = 0,
    /** One chat session. */
    val conversation_id: String,
    val user_id: Long,
    val task_id: String? = null,
    val role: ConversationRole,
    val text: String,
    val agent_code: String? = null,
    val intent_code: String? = null,
    /** Shown under an answer, e.g. "Processed on-device · source: your vault (2 records)". */
    val provenance: String? = null,
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val created_at: String = VaultTime.now(),
)

@Entity(
    tableName = "execution_log",
    foreignKeys = [
        ForeignKey(NegotiatorTaskEntity::class, ["task_id"], ["task_id"], onDelete = CASCADE),
        ForeignKey(AiRequestLogEntity::class, ["ai_request_id"], ["ai_request_id"], onDelete = SET_NULL),
    ],
    indices = [
        Index(value = ["task_id"], name = "idx_execution_task"),
        Index(value = ["ai_request_id"], name = "idx_execution_ai_request"),
        Index(value = ["created_at"], name = "idx_execution_date"),
    ],
)
data class ExecutionLogEntity(
    @PrimaryKey(autoGenerate = true) val execution_id: Long = 0,
    val task_id: String,
    /** The policy decision this step ran under, if it read vault data. */
    val ai_request_id: Long? = null,
    val agent_code: String,
    val intent_code: String,
    val workflow_code: String,
    val step_no: Int,
    /** TOOL, LLM, ASK_USER, APPROVAL, BRANCH or ANSWER. */
    val step_type: String,
    val tool_code: String? = null,
    val prompt_code: String? = null,
    /** RULES, NANO or RULES_FALLBACK. */
    val router_source: String? = null,
    val status: ExecutionStatus,
    val record_count: Int? = null,
    val duration_ms: Long = 0,
    /** A short fixed code such as NOT_GRANTED or MODEL_UNAVAILABLE; never a data value. */
    val error_code: String? = null,
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val created_at: String = VaultTime.now(),
)

@Dao
interface ConversationDao {
    @Insert suspend fun insertTurn(turn: ConversationTurnEntity): Long

    /** The newest [limit] turns of [userId], oldest first. */
    @Query(
        """SELECT * FROM (SELECT * FROM conversation_history WHERE user_id = :userId
           ORDER BY created_at DESC, turn_id DESC LIMIT :limit) ORDER BY created_at, turn_id""",
    )
    suspend fun recentTurns(userId: Long, limit: Int): List<ConversationTurnEntity>

    @Query("DELETE FROM conversation_history WHERE user_id = :userId")
    suspend fun clearTurns(userId: Long): Int

    @Query("DELETE FROM conversation_history WHERE user_id = :userId AND created_at < :before")
    suspend fun deleteTurnsBefore(userId: Long, before: String): Int

    @Insert suspend fun insertExecution(row: ExecutionLogEntity): Long

    /** The newest [limit] step rows of [userId]'s tasks, newest first. */
    @Query(
        """SELECT e.* FROM execution_log e JOIN negotiator_task t ON t.task_id = e.task_id
           WHERE t.user_id = :userId ORDER BY e.execution_id DESC LIMIT :limit""",
    )
    suspend fun recentExecutions(userId: Long, limit: Int): List<ExecutionLogEntity>

    @Query("SELECT * FROM execution_log WHERE task_id = :taskId ORDER BY execution_id")
    suspend fun executionsForTask(taskId: String): List<ExecutionLogEntity>
}
