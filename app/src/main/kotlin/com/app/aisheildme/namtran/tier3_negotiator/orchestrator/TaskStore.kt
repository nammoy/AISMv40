package com.app.aisheildme.namtran.tier3_negotiator.orchestrator

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NegotiatorTaskEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NegotiatorTaskStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultTime
import com.app.aisheildme.namtran.tier2_vault.gateway.TaskVault
import com.app.aisheildme.namtran.tier3_negotiator.TaskState
import com.app.aisheildme.namtran.tier3_negotiator.TaskSummary
import com.app.aisheildme.namtran.tier3_negotiator.memory.TaskContext
import com.app.aisheildme.namtran.tier3_negotiator.router.Industry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/** A task as Tier 3 sees it. */
data class TaskRecord(
    val taskId: String,
    val userId: Long,
    val title: String,
    val state: TaskState,
    val industry: Industry? = null,
    val intent: String? = null,
    val context: TaskContext = TaskContext(),
    val pendingPrompt: String? = null,
    val resultText: String? = null,
    val failureReason: String? = null,
    val createdAt: String = VaultTime.now(),
    val updatedAt: String = createdAt,
)

/** Saves and loads [TaskRecord]s through the vault's [TaskVault], mapping to and from the table row. */
@Singleton
class TaskStore @Inject constructor(
    private val vault: TaskVault,
) {
    suspend fun insert(record: TaskRecord) = vault.insert(record.toEntity())

    suspend fun get(taskId: String): TaskRecord? = vault.byId(taskId)?.toRecord()

    /** Saves [record] and stamps `updated_at`; returns what was saved. */
    suspend fun save(record: TaskRecord): TaskRecord {
        val stamped = record.copy(updatedAt = VaultTime.now())
        vault.update(stamped.toEntity())
        return stamped
    }

    fun observe(userId: Long): Flow<List<TaskSummary>> =
        vault.observeForUser(userId).map { rows -> rows.map { it.toRecord().toSummary() } }

    suspend fun inState(state: TaskState): List<TaskRecord> =
        vault.withStatus(state.toStatus()).map { it.toRecord() }
}

internal fun TaskRecord.toSummary() = TaskSummary(
    taskId = taskId,
    title = title,
    state = state,
    updatedAtEpochMs = epochMs(updatedAt),
)

private val VAULT_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

private fun epochMs(vaultTime: String): Long = try {
    LocalDateTime.parse(vaultTime, VAULT_TIME).toInstant(ZoneOffset.UTC).toEpochMilli()
} catch (e: Exception) {
    0L
}

private fun TaskState.toStatus() = NegotiatorTaskStatus.valueOf(name)
private fun NegotiatorTaskStatus.toState() = TaskState.valueOf(name)

private fun TaskRecord.toEntity() = NegotiatorTaskEntity(
    task_id = taskId,
    user_id = userId,
    title = title,
    status = state.toStatus(),
    industry = industry?.name,
    intent = intent,
    context_json = context.toJson(),
    pending_prompt = pendingPrompt,
    result_text = resultText,
    failure_reason = failureReason,
    created_at = createdAt,
    updated_at = updatedAt,
)

private fun NegotiatorTaskEntity.toRecord() = TaskRecord(
    taskId = task_id,
    userId = user_id,
    title = title,
    state = status.toState(),
    industry = industry?.let { name -> Industry.entries.firstOrNull { it.name == name } },
    intent = intent,
    context = TaskContext.fromJson(context_json),
    pendingPrompt = pending_prompt,
    resultText = result_text,
    failureReason = failure_reason,
    createdAt = created_at,
    updatedAt = updated_at,
)
