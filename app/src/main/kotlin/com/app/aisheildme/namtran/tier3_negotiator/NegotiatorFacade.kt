package com.app.aisheildme.namtran.tier3_negotiator

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Tier 1 → Tier 3 contract. Screens talk to the AI Negotiator only through this interface.
 * Implemented by `orchestrator.Orchestrator`.
 */
interface NegotiatorFacade {
    /** Starts a task from what the user typed or said; emits until the task ends. */
    fun submit(input: UserInput): Flow<TaskUpdate>

    /** Answers a question or approval a running task is waiting for. */
    suspend fun respond(taskId: String, answer: UserAnswer)

    /** All tasks, newest first, for the task list screen. */
    fun tasks(): Flow<List<TaskSummary>>

    /**
     * The signed-in user's recent chat turns, oldest first, and the task still waiting for a reply
     * (if any), so the chat can be restored after the app was closed.
     */
    suspend fun history(limit: Int = HISTORY_LIMIT): ChatHistory = ChatHistory.EMPTY

    /** Deletes the signed-in user's chat history (Profile > Clear conversation history). Returns how many turns. */
    suspend fun clearHistory(): Int = 0

    /**
     * Updates of [taskId] from now until it ends. Used to follow a task restored from [history],
     * whose original [submit] flow is gone; subscribe before calling [respond].
     */
    fun follow(taskId: String): Flow<TaskUpdate> = emptyFlow()

    companion object {
        const val HISTORY_LIMIT = 50
    }
}

data class UserInput(val text: String)

/** One restored chat line. [fromUser] false = the assistant. */
data class HistoryTurn(val fromUser: Boolean, val text: String, val provenance: String? = null, val taskId: String? = null)

data class ChatHistory(
    val turns: List<HistoryTurn>,
    /** A task waiting for the user's reply, with its question. */
    val waitingTaskId: String? = null,
    val waitingQuestion: String? = null,
) {
    companion object {
        val EMPTY = ChatHistory(emptyList())
    }
}

enum class TaskState { RUNNING, WAITING_FOR_USER, COMPLETED, FAILED, CANCELLED }

data class TaskSummary(val taskId: String, val title: String, val state: TaskState, val updatedAtEpochMs: Long)

/** What the approval sheet shows before anything leaves the device. */
data class ApprovalRequest(
    val recipient: String,
    val purpose: String,
    /** Data category codes that will be shared (see `DataCategory.code`). */
    val categories: List<String>,
    /** Policy decision behind the request, e.g. "MINIMIZE: diagnosis withheld". */
    val policyNote: String,
)

sealed interface TaskUpdate {
    val taskId: String

    data class Progress(override val taskId: String, val message: String) : TaskUpdate
    data class NeedsAnswer(override val taskId: String, val question: String) : TaskUpdate
    data class NeedsApproval(override val taskId: String, val request: ApprovalRequest) : TaskUpdate
    data class Completed(override val taskId: String, val answer: String, val provenance: String) : TaskUpdate
    data class Failed(override val taskId: String, val reason: String) : TaskUpdate
    data class Cancelled(override val taskId: String) : TaskUpdate
}

/** True for the last update a task emits. */
val TaskUpdate.isFinal: Boolean
    get() = this is TaskUpdate.Completed || this is TaskUpdate.Failed || this is TaskUpdate.Cancelled

sealed interface UserAnswer {
    data class Text(val text: String) : UserAnswer
    data object Approve : UserAnswer
    data object Reject : UserAnswer
    data object Cancel : UserAnswer
}
