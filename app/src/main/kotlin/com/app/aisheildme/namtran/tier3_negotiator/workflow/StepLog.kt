package com.app.aisheildme.namtran.tier3_negotiator.workflow

import com.app.aisheildme.namtran.tier3_negotiator.config.db.StepType

/** How a workflow step ended (stored as `execution_log.status`). */
enum class StepStatus { OK, ASKED, AWAITING_APPROVAL, DENIED, FAILED, SKIPPED }

/**
 * One workflow step that ran (step 2.0e). It says what ran and how it ended, never the data it read:
 * [errorCode] is one of the fixed codes in [WorkflowRunner] (e.g. `NOT_GRANTED`), not a message.
 */
data class StepEvent(
    val workflowCode: String,
    val stepNo: Int,
    val type: StepType,
    val status: StepStatus,
    val toolCode: String? = null,
    val promptCode: String? = null,
    val records: Int? = null,
    val durationMs: Long = 0,
    val errorCode: String? = null,
)

/** Where the runner reports each step; the orchestrator writes them to `execution_log`. */
fun interface StepLog {
    suspend fun record(event: StepEvent)

    companion object {
        val NONE = StepLog { }
    }
}
