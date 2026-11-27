package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.ForeignKey.Companion.CASCADE
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/*
 * AI NEGOTIATOR TASKS (v7). Not part of the 3NF schema file: this is Tier 3's working state for a
 * running task (what the user asked, where the task is, the question it is waiting on), stored in
 * the encrypted vault so a task survives the app being closed. Long-term facts stay in the 3NF
 * tables; context_json only holds the task's own slots, results and conversation turns.
 */

/** Lifecycle of a negotiator task. Tier 3 maps this to its own `TaskState` by name. */
enum class NegotiatorTaskStatus { RUNNING, WAITING_FOR_USER, COMPLETED, FAILED, CANCELLED }

@Entity(
    tableName = "negotiator_task",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
    ],
    indices = [
        Index(value = ["user_id", "updated_at"], name = "idx_negotiator_task_user_updated"),
        Index(value = ["status"], name = "idx_negotiator_task_status"),
    ],
)
data class NegotiatorTaskEntity(
    @PrimaryKey val task_id: String,
    val user_id: Long,
    val title: String,
    val status: NegotiatorTaskStatus,
    /** Industry the router chose (e.g. HEALTHCARE); null until routed or when nothing matched. */
    val industry: String? = null,
    val intent: String? = null,
    @ColumnInfo(defaultValue = "'{}'") val context_json: String = "{}",
    /** The question or approval the task is waiting on, while status is WAITING_FOR_USER. */
    val pending_prompt: String? = null,
    val result_text: String? = null,
    val failure_reason: String? = null,
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val created_at: String = VaultTime.now(),
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val updated_at: String = VaultTime.now(),
)

@Dao
interface NegotiatorTaskDao {
    @Insert suspend fun insert(task: NegotiatorTaskEntity)
    @Update suspend fun update(task: NegotiatorTaskEntity)

    @Query("SELECT * FROM negotiator_task WHERE task_id = :taskId")
    suspend fun byId(taskId: String): NegotiatorTaskEntity?

    @Query("SELECT * FROM negotiator_task WHERE user_id = :userId ORDER BY updated_at DESC, created_at DESC")
    fun observeForUser(userId: Long): Flow<List<NegotiatorTaskEntity>>

    @Query("SELECT * FROM negotiator_task WHERE status = :status")
    suspend fun withStatus(status: NegotiatorTaskStatus): List<NegotiatorTaskEntity>
}
